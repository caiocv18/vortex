"""Sends the Online Retail II slice through the Vortex API, once, and proves it against the API.

``python -m vortex_common.carga`` runs in the dbt venv of the Airflow image (it needs duckdb) and reads its
settings from the environment; see ``main``. It assumes a single load running at a time: the DAG
guarantees it with max_active_runs=1 and the pool duckdb_writer.
"""

from __future__ import annotations

import json
import logging
import os
import re
import sys
import time
from collections import Counter
from collections.abc import Callable, Mapping
from pathlib import Path
from typing import Any

import duckdb

from vortex_common import recorte
from vortex_common.recorte import Movimento, Produto
from vortex_common.registro import PENDENTE, Carga, Registro
from vortex_common.vortex_client import VortexClient

LOG = logging.getLogger("retail_carga")

PRODUTOS = "/api/produtos"
MOVIMENTOS = "/api/movimentos"
TIPOS = "/api/tipos-produto"

# Time for a product POST that lost its answer to commit before the product is declared missing
ESPERA_SEGUNDOS = 5
# The same for a movement, counted from its POST: the API may hold the transaction for the 60 s its Kafka
# producer blocks without a broker, and until it commits no query shows the movement
PRAZO_COMMIT_SEGUNDOS = 90
PROGRESSO_A_CADA = 500
PRODUTO_DA_CARGA = re.compile(r" \[[^\[\]]+\]$")


class CargaError(RuntimeError):
    """The API and the ledger disagree in a way that the load must not fix on its own."""


class CargaRetail:
    def __init__(
        self,
        cliente: VortexClient,
        con: duckdb.DuckDBPyConnection,
        *,
        dormir: Callable[[float], None] = time.sleep,
    ) -> None:
        self._cliente = cliente
        self._con = con
        self._registro = Registro(con)
        self._dormir = dormir

    def executar(self, n_produtos: int, n_semanas: int) -> dict[str, Any]:
        carga = self._preflight(n_produtos, n_semanas)
        produto_ids = self._criar_produtos(carga)
        self._enviar_movimentos(carga, produto_ids)
        resumo = self._conferir(carga, produto_ids)
        LOG.info("load %s", json.dumps(resumo))
        return resumo

    def exportar(self, carga_id: int, destino: Path) -> None:
        """The ledger's ids for the Kafka check, which runs in a Python without duckdb."""
        movimentos = [
            {
                "movimentoId": m.movimento_id,
                "produtoId": m.produto_id,
                "tipoMovimentacao": m.tipo,
                "quantidadeMovimentada": m.quantidade,
            }
            for m in self._registro.enviados(carga_id)
        ]
        destino.parent.mkdir(parents=True, exist_ok=True)
        parcial = destino.with_suffix(".part")
        # The ids restart with the in-memory database, so the topic may hold the same ones from an older load
        aberta_em = self._registro.aberta_em_ms(carga_id)
        parcial.write_text(
            json.dumps({"cargaId": carga_id, "abertaEmMs": aberta_em, "movimentos": movimentos}),
            encoding="utf-8",
        )
        parcial.replace(destino)

    def _preflight(self, n_produtos: int, n_semanas: int) -> Carga:
        """Resumes the open load, or opens one when the API has nothing of it."""
        na_api = self._produtos_da_carga()
        carga = self._registro.aberta()
        mesmos_parametros = carga is not None and (carga.n_produtos, carga.n_semanas) == (
            n_produtos,
            n_semanas,
        )
        if carga is None and na_api:
            raise CargaError(
                f"the API has {len(na_api)} products of a load that this warehouse does not know: "
                "bring that warehouse back, or restart the Vortex in light mode to empty its database"
            )
        if carga is None:
            return self._abrir(n_produtos, n_semanas)

        registrados = self._registro.produtos(carga.carga_id)
        enviou_algo = any(pid is not None for _, pid in registrados)
        if not na_api:
            # The H2 of the light mode was recreated (the old ids mean nothing now), or nothing was ever sent
            if enviou_algo or not mesmos_parametros:
                LOG.info("the API has no product of load %d: opening a new one", carga.carga_id)
                return self._abrir(n_produtos, n_semanas)
            return carga

        self._exigir_produtos(carga, registrados, na_api)
        if not mesmos_parametros:
            raise CargaError(
                f"load {carga.carga_id} is open with n_produtos={carga.n_produtos} and "
                f"n_semanas={carga.n_semanas}: run it with the same values"
            )
        LOG.info("resuming load %d", carga.carga_id)
        return carga

    @staticmethod
    def _exigir_produtos(
        carga: Carga, registrados: list[tuple[Produto, int | None]], na_api: dict[int, str]
    ) -> None:
        """Every id in the ledger still is the same product: a recreated database hands the ids out again."""
        ausentes = [pid for p, pid in registrados if pid is not None and na_api.get(pid) != p.descricao]
        if ausentes:
            raise CargaError(
                f"{len(ausentes)} products of load {carga.carga_id} are missing or changed in the API, "
                f"first id {ausentes[0]}"
            )

    def _abrir(self, n_produtos: int, n_semanas: int) -> Carga:
        produtos, semanas = recorte.ler(self._con, n_produtos, n_semanas)
        movimentos = recorte.planejar(semanas)
        carga = self._registro.abrir(n_produtos, n_semanas, produtos, movimentos)
        LOG.info("opened load %d: %d products, %d movements", carga.carga_id, len(produtos), len(movimentos))
        return carga

    def _produtos_da_carga(self) -> dict[int, str]:
        return {
            p["id"]: p["descricao"]
            for p in self._cliente.listar(PRODUTOS, q="[")
            if PRODUTO_DA_CARGA.search(p["descricao"])
        }

    def _criar_produtos(self, carga: Carga) -> dict[str, int]:
        """Creates what is missing and returns stock code to product id."""
        registrados = self._registro.produtos(carga.carga_id)
        ids = {p.codigo: pid for p, pid in registrados if pid is not None}
        faltantes = [p for p, pid in registrados if pid is None]
        if not faltantes:
            return ids

        # A previous run may have died between the 201 and the ledger, or on a POST still committing
        self._dormir(ESPERA_SEGUNDOS)
        na_api = self._produtos_da_carga()
        self._exigir_produtos(carga, registrados, na_api)
        por_descricao: dict[str, list[int]] = {}
        for pid, descricao in na_api.items():
            por_descricao.setdefault(descricao, []).append(pid)
        tipos = self._garantir_tipos({p.tipo_produto for p in faltantes})

        for produto in faltantes:
            existentes = por_descricao.get(produto.descricao, [])
            if len(existentes) > 1:
                raise CargaError(f"the API has {len(existentes)} products named {produto.descricao!r}")
            produto_id = (
                existentes[0]
                if existentes
                else self._cliente.criar(
                    PRODUTOS,
                    {
                        "descricao": produto.descricao,
                        "valorFornecedor": float(produto.valor_fornecedor),
                        "quantidadeEmEstoque": 0,
                        "tipoProdutoId": tipos[produto.tipo_produto],
                    },
                )
            )
            self._registro.gravar_produto(carga.carga_id, produto.codigo, produto_id)
            ids[produto.codigo] = produto_id
        return ids

    def _garantir_tipos(self, nomes: set[str]) -> dict[str, int]:
        """Types are resolved by name on every run: a stored id could come from a recreated database."""
        tipos: dict[str, int] = {}
        for tipo in self._cliente.obter(TIPOS):
            tipos.setdefault(tipo["nome"], tipo["id"])
        for nome in sorted(nomes - tipos.keys()):
            tipos[nome] = self._cliente.criar(TIPOS, {"nome": nome})
        return tipos

    def _enviar_movimentos(self, carga: Carga, produto_ids: dict[str, int]) -> None:
        a_enviar = self._registro.a_enviar(carga.carga_id)
        for feitos, (movimento, status) in enumerate(a_enviar, start=1):
            produto_id = produto_ids[movimento.codigo]
            movimento_id = None
            if status == PENDENTE:
                movimento_id = self._reconciliar(carga, movimento, produto_id)
            if movimento_id is None:
                self._registro.marcar_pendente(carga.carga_id, movimento.sequencia)
                movimento_id = self._cliente.criar(
                    MOVIMENTOS,
                    {
                        "tipoMovimentacao": movimento.tipo,
                        "quantidadeMovimentada": movimento.quantidade,
                        "produtoId": produto_id,
                    },
                )
            self._registro.marcar_enviado(carga.carga_id, movimento.sequencia, movimento_id)
            if feitos % PROGRESSO_A_CADA == 0:
                LOG.info("%d of %d movements sent", feitos, len(a_enviar))

    def _reconciliar(self, carga: Carga, movimento: Movimento, produto_id: int) -> int | None:
        """The id of a movement whose answer was lost, or None when the API never recorded it."""
        registrados = {m.movimento_id for m in self._registro.enviados(carga.carga_id)}
        for ultima in (False, True):
            if ultima:
                idade = self._registro.segundos_pendente(carga.carga_id, movimento.sequencia)
                self._dormir(min(max(PRAZO_COMMIT_SEGUNDOS - idade, 0), PRAZO_COMMIT_SEGUNDOS))
            candidatos = [
                m["id"]
                for m in self._cliente.listar(MOVIMENTOS, q=f"[{movimento.codigo}]", tipo=movimento.tipo)
                if m["produtoId"] == produto_id
                and m["quantidadeMovimentada"] == movimento.quantidade
                and m["id"] not in registrados
            ]
            if len(candidatos) > 1:
                raise CargaError(
                    f"movement {movimento.sequencia} of load {carga.carga_id} matches {len(candidatos)} "
                    f"unregistered movements of the API: {candidatos}"
                )
            if candidatos:
                LOG.info("pending movement %d found as id %d", movimento.sequencia, candidatos[0])
                return candidatos[0]
        LOG.info("pending movement %d is not in the API: sending it", movimento.sequencia)
        return None

    def _conferir(self, carga: Carga, produto_ids: dict[str, int]) -> dict[str, Any]:
        """Same ids, products, types and quantities on both sides, and the stock they add up to."""
        da_carga = set(produto_ids.values())
        enviados = self._registro.enviados(carga.carga_id)
        registro = Counter((m.movimento_id, m.produto_id, m.tipo, m.quantidade) for m in enviados)
        api = Counter(
            (m["id"], m["produtoId"], m["tipoMovimentacao"], m["quantidadeMovimentada"])
            for m in self._cliente.listar(MOVIMENTOS, q="[")
            if m["produtoId"] in da_carga
        )
        if registro != api:
            raise CargaError(
                f"{(registro - api).total()} movements only in the ledger and "
                f"{(api - registro).total()} only in the API"
            )

        produtos = [p for p in self._cliente.listar(PRODUTOS, q="[") if p["id"] in da_carga]
        self._exigir_produtos(
            carga, self._registro.produtos(carga.carga_id), {p["id"]: p["descricao"] for p in produtos}
        )
        esperado = dict.fromkeys(da_carga, 0)
        for m in enviados:
            esperado[m.produto_id] += m.quantidade if m.tipo == "ENTRADA" else -m.quantidade
        estoque = {p["id"]: p["quantidadeEmEstoque"] for p in produtos}
        divergentes = [pid for pid, saldo in esperado.items() if estoque.get(pid) != saldo]
        if divergentes:
            raise CargaError(f"stock differs from the ledger on products {divergentes}")

        return {
            "cargaId": carga.carga_id,
            "produtos": len(da_carga),
            "movimentos": len(enviados),
            "porTipo": dict(Counter(m.tipo for m in enviados)),
            "posts": self._cliente.posts,
        }


def main(ambiente: Mapping[str, str] = os.environ) -> int:
    logging.basicConfig(level=logging.INFO, format="%(message)s", stream=sys.stdout)
    usuario = ambiente.get("RETAIL_LOADER_USER")
    senha = ambiente.get("RETAIL_LOADER_PASSWORD")
    if not usuario or not senha:
        LOG.error(
            "RETAIL_LOADER_USER and RETAIL_LOADER_PASSWORD are not set: create-retail-loader.sh does it"
        )
        return 1
    warehouse = Path(ambiente["VORTEX_DW_PATH"])
    if not warehouse.exists():
        LOG.error("%s does not exist: run the DAG retail_ingest first", warehouse)
        return 1
    cliente = VortexClient(ambiente["VORTEX_BASE_URL"], ambiente["VORTEX_AUTH_URL"], usuario, senha)
    # Closed on every way out: an open connection would make the next dbt build fail on the file lock
    with duckdb.connect(str(warehouse)) as con:
        carga = CargaRetail(cliente, con)
        resumo = carga.executar(int(ambiente["RETAIL_N_PRODUTOS"]), int(ambiente["RETAIL_N_SEMANAS"]))
        carga.exportar(resumo["cargaId"], Path(ambiente["RETAIL_EXPORT_PATH"]))
    return 0


if __name__ == "__main__":  # pragma: no cover
    sys.exit(main())
