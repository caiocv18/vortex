"""A stateful stand-in for the two Vortex services, mounted under a real requests.Session."""

from __future__ import annotations

import json
from collections.abc import Callable
from datetime import datetime, timedelta
from decimal import Decimal
from typing import Any
from urllib.parse import parse_qs, urlsplit

import duckdb
import pytest
import requests
from requests.adapters import BaseAdapter

from vortex_common.vortex_client import VortexClient

APP = "http://app:8080"
AUTH = "http://auth:8081"
USUARIO = "retail-loader"
SENHA = "not-a-real-password"


class VortexFalso(BaseAdapter):
    """Keeps products, types and movements, applies the stock rules and pages like the API.

    ``depois`` runs after a request was recorded and before its answer is delivered, which is where a
    timeout or a crash hurts; ``antes`` runs before anything is recorded and may answer by itself.
    """

    def __init__(self) -> None:
        super().__init__()
        self.reiniciar()
        self.chamadas: list[tuple[str, str]] = []
        self.cabecalhos: list[dict[str, str]] = []
        self.validos: set[str] = set()
        self.emitidos = 0
        self.antes: Callable[[str, str], tuple[int, Any] | None] = lambda metodo, caminho: None
        self.depois: Callable[[str, str], None] = lambda metodo, caminho: None

    def reiniciar(self) -> None:
        """A new H2: the demo seed only, ids from the start."""
        self.tipos = [{"id": 10, "nome": "Decoração"}]
        self.produtos = [
            {
                "id": 1,
                "descricao": "Vaso",
                "quantidadeEmEstoque": 5,
                "tipoProdutoId": 10,
                "valorFornecedor": 1,
            }
        ]
        self.movimentos = [
            {"id": 1, "produtoId": 1, "tipoMovimentacao": "ENTRADA", "quantidadeMovimentada": 5}
        ]

    def posts(self, caminho: str) -> int:
        return self.chamadas.count(("POST", caminho))

    def send(self, request, **opcoes):
        url = urlsplit(request.url)
        self.chamadas.append((request.method, url.path))
        self.cabecalhos.append(dict(request.headers))
        resposta = self.antes(request.method, url.path)
        if resposta is None:
            corpo = json.loads(request.body) if request.body else None
            filtros = {k: v[0] for k, v in parse_qs(url.query).items()}
            resposta = self._atender(request, url.path, filtros, corpo)
        self.depois(request.method, url.path)
        return self._resposta(request, *resposta)

    def close(self) -> None:
        pass

    def _atender(self, request, caminho, filtros, corpo) -> tuple[int, Any]:
        if caminho.startswith("/api/auth/"):
            return self._token(caminho, corpo)
        if request.headers.get("Authorization", "").removeprefix("Bearer ") not in self.validos:
            return 401, ""
        if request.method == "GET":
            if caminho == "/api/tipos-produto":
                return 200, self.tipos
            lista = {"/api/produtos": self.produtos, "/api/movimentos": self.movimentos}[caminho]
            return 200, self._pagina(lista, filtros)
        return self._gravar(caminho, corpo)

    def _token(self, caminho, corpo) -> tuple[int, Any]:
        if caminho.endswith("login"):
            aceito = corpo == {"identifier": USUARIO, "password": SENHA}
        else:
            aceito = corpo == {"refreshToken": f"refresh-{self.emitidos}"}
        if not aceito:
            return 401, {"success": False}
        self.emitidos += 1
        token = f"access-{self.emitidos}"
        self.validos = {token}
        # The service rotates the refresh token: only the last one renews
        renovacao = f"refresh-{self.emitidos}"
        return 200, {"data": {"accessToken": token, "refreshToken": renovacao, "expiresIn": 900}}

    def _pagina(self, lista, filtros) -> dict[str, Any]:
        nomes = {p["id"]: p["descricao"] for p in self.produtos}
        q = filtros.get("q", "").lower()
        achados = [
            item
            for item in sorted(lista, key=lambda i: i["id"])
            if q in (item.get("descricao") or nomes[item["produtoId"]]).lower()
            and filtros.get("tipo") in (None, item.get("tipoMovimentacao"))
        ]
        pagina, tamanho = int(filtros["page"]), int(filtros["size"])
        assert filtros["sort"] == "id,asc"
        assert tamanho <= 100
        return {
            "content": achados[pagina * tamanho : (pagina + 1) * tamanho],
            "page": {"totalPages": -(-len(achados) // tamanho)},
        }

    def _gravar(self, caminho, corpo) -> tuple[int, Any]:
        lista = {
            "/api/tipos-produto": self.tipos,
            "/api/produtos": self.produtos,
            "/api/movimentos": self.movimentos,
        }[caminho]
        if caminho == "/api/movimentos":
            produto = next(p for p in self.produtos if p["id"] == corpo["produtoId"])
            sinal = 1 if corpo["tipoMovimentacao"] == "ENTRADA" else -1
            saldo = produto["quantidadeEmEstoque"] + sinal * corpo["quantidadeMovimentada"]
            if saldo < 0:
                return 400, {"errorCode": "ESTOQUE_INSUFICIENTE"}
            produto["quantidadeEmEstoque"] = saldo
            self.menor_saldo = min(getattr(self, "menor_saldo", saldo), saldo)
        novo = {"id": max(i["id"] for i in lista) + 1, **corpo}
        lista.append(novo)
        return 201, novo

    @staticmethod
    def _resposta(request, status: int, corpo: Any) -> requests.Response:
        resposta = requests.Response()
        resposta.status_code = status
        resposta.url = request.url
        resposta.request = request
        resposta._content = corpo.encode() if isinstance(corpo, str) else json.dumps(corpo).encode()
        return resposta


@pytest.fixture
def api() -> VortexFalso:
    return VortexFalso()


@pytest.fixture
def novo_cliente(api):
    """A client per run, as each task run is a process of its own."""

    def criar(**opcoes) -> VortexClient:
        sessao = requests.Session()
        sessao.mount("http://", api)
        opcoes.setdefault("dormir", lambda segundos: None)
        return VortexClient(APP, AUTH, USUARIO, SENHA, sessao=sessao, **opcoes)

    return criar


ULTIMA_SEGUNDA = datetime(2011, 12, 5, 10)


def criar_ouro(con: duckdb.DuckDBPyConnection, vendas: list[tuple[str, int, str, int]]) -> None:
    """The gold tables with one line per (code, weeks before the last one, type, quantity)."""
    con.execute("create schema if not exists ouro")
    con.execute(
        "create or replace table ouro.dim_produto"
        " (produto_id varchar, descricao varchar, tipo_produto varchar, valor_fornecedor decimal(12, 2))"
    )
    con.execute(
        "create or replace table ouro.fct_movimento"
        " (produto_id varchar, tipo_movimento varchar, quantidade bigint, data_original timestamp)"
    )
    for codigo in sorted({v[0] for v in vendas}):
        tipo = "Decoração" if codigo < "B" else "OUTROS"
        con.execute(
            "insert into ouro.dim_produto values (?, ?, ?, ?)",
            [codigo, f"ITEM {codigo}", tipo, Decimal("1.23")],
        )
    for codigo, semanas, tipo, quantidade in vendas:
        con.execute(
            "insert into ouro.fct_movimento values (?, ?, ?, ?)",
            [codigo, tipo, quantidade, ULTIMA_SEGUNDA - timedelta(weeks=semanas)],
        )


VENDAS = [
    ("A1", 0, "SAIDA", 30),
    ("A1", 0, "SAIDA", 20),
    ("A1", 1, "SAIDA", 5),
    ("A1", 1, "ENTRADA", 40),
    ("B2", 1, "SAIDA", 12),
    ("B2", 0, "ENTRADA", 2),
    ("C3", 0, "SAIDA", 3),
    ("D4", 0, "ENTRADA", 9),
    ("B2", 2, "SAIDA", 1000),
]


@pytest.fixture
def warehouse(tmp_path):
    """Two weeks in the window; D4 only came back and the 1000 units of B2 are older than it."""
    caminho = tmp_path / "vortex_dw.duckdb"
    with duckdb.connect(str(caminho)) as con:
        criar_ouro(con, VENDAS)
    return caminho


@pytest.fixture
def con(warehouse):
    with duckdb.connect(str(warehouse)) as conexao:
        yield conexao
