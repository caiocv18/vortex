"""Proves one Kafka event per movement of the load.

A 201 does not prove the event: the application sends it asynchronously and a failure only reaches its log.
``python -m vortex_common.eventos`` runs in Airflow's own Python, which has confluent-kafka but no duckdb,
so it reads the ids that ``carga`` exported. It joins no group and commits no offset.
"""

from __future__ import annotations

import json
import logging
import os
import sys
import time
from collections import Counter
from collections.abc import Callable, Mapping
from pathlib import Path
from typing import Any

from confluent_kafka import Consumer, TopicPartition

LOG = logging.getLogger("retail_carga")

TOPICO = "vortex.movimento.estoque"
CAMPOS = ("movimentoId", "produtoId", "tipoMovimentacao", "quantidadeMovimentada")
KAFKA_TIMEOUT_SEGUNDOS = 30
# How long the last events of the load may take to show up
PRAZO_SEGUNDOS = 60
INTERVALO_SEGUNDOS = 2


class EventosError(RuntimeError):
    """The topic does not hold exactly one event per movement of the load."""


def ler_topico(
    consumidor: Consumer, desde_ms: int = 0, topico: str = TOPICO
) -> tuple[list[dict[str, Any]], dict[int, int]]:
    """The events since desde_ms up to the topic's current end, and the end offset of each partition.

    The in-memory database of the light mode hands out the same movement ids after a restart, so an event
    older than the load is another movement.
    """
    metadados = consumidor.list_topics(topico, timeout=KAFKA_TIMEOUT_SEGUNDOS).topics[topico]
    if metadados.error is not None or not metadados.partitions:
        raise EventosError(f"topic {topico} is not available: {metadados.error}")
    fins: dict[int, int] = {}
    inicio = []
    for particao in sorted(metadados.partitions):
        baixo, alto = consumidor.get_watermark_offsets(
            TopicPartition(topico, particao), timeout=KAFKA_TIMEOUT_SEGUNDOS
        )
        fins[particao] = alto
        if baixo < alto:
            inicio.append(TopicPartition(topico, particao, baixo))

    eventos = []
    abertas = {tp.partition for tp in inicio}
    consumidor.assign(inicio)
    while abertas:
        mensagem = consumidor.poll(KAFKA_TIMEOUT_SEGUNDOS)
        if mensagem is None:
            raise EventosError(
                f"no message in {KAFKA_TIMEOUT_SEGUNDOS}s, partitions {sorted(abertas)} unread"
            )
        if mensagem.error() is not None:
            raise EventosError(f"read failed: {mensagem.error()}")
        particao = mensagem.partition()
        # Events written after the end was read belong to the next pass
        if mensagem.offset() < fins[particao] and mensagem.timestamp()[1] >= desde_ms:
            eventos.append(json.loads(mensagem.value()))
        if mensagem.offset() + 1 >= fins[particao]:
            abertas.discard(particao)
    return eventos, fins


def comparar(movimentos: list[dict[str, Any]], eventos: list[dict[str, Any]]) -> dict[str, Any]:
    """Missing, repeated, different and unexpected events, looking only at the products of the load."""
    esperados = {m["movimentoId"]: m for m in movimentos}
    produtos = {m["produtoId"] for m in movimentos}
    da_carga = [e for e in eventos if e["movimentoId"] in esperados or e["produtoId"] in produtos]
    vistos = Counter(e["movimentoId"] for e in da_carga)
    return {
        "faltantes": sorted(esperados.keys() - vistos.keys()),
        "repetidos": sorted(i for i, vezes in vistos.items() if vezes > 1),
        "estranhos": sorted(vistos.keys() - esperados.keys()),
        "divergentes": sorted(
            {
                e["movimentoId"]
                for e in da_carga
                if (m := esperados.get(e["movimentoId"])) and any(e[c] != m[c] for c in CAMPOS)
            }
        ),
        "deOutrosProdutos": len(eventos) - len(da_carga),
    }


def conferir(
    consumidor: Consumer,
    movimentos: list[dict[str, Any]],
    desde_ms: int,
    *,
    relogio: Callable[[], float] = time.monotonic,
    dormir: Callable[[float], None] = time.sleep,
) -> dict[str, Any]:
    """Waits for the last events, then fails unless the topic matches the ledger."""
    prazo = relogio() + PRAZO_SEGUNDOS
    while True:
        eventos, fins = ler_topico(consumidor, desde_ms)
        resultado = comparar(movimentos, eventos)
        if not resultado["faltantes"] or relogio() >= prazo:
            break
        dormir(INTERVALO_SEGUNDOS)
    problemas = {
        nome: (len(ids), ids[:5]) for nome, ids in resultado.items() if nome != "deOutrosProdutos" and ids
    }
    if problemas:
        raise EventosError(f"the topic does not match the ledger (count, first ids): {problemas}")
    return {
        "movimentos": len(movimentos),
        "eventosDeOutrosProdutos": resultado["deOutrosProdutos"],
        "offsetsFinais": fins,
    }


def main(ambiente: Mapping[str, str] = os.environ) -> int:
    logging.basicConfig(level=logging.INFO, format="%(message)s", stream=sys.stdout)
    exportado = json.loads(Path(ambiente["RETAIL_EXPORT_PATH"]).read_text(encoding="utf-8"))
    consumidor = Consumer(
        {
            "bootstrap.servers": ambiente["KAFKA_BOOTSTRAP_SERVERS"],
            # librdkafka asks for a group id even with assign(); nothing is ever committed under it
            "group.id": "retail-carga-conferencia",
            "enable.auto.commit": False,
        }
    )
    try:
        resumo = conferir(consumidor, exportado["movimentos"], exportado["abertaEmMs"])
    finally:
        consumidor.close()
    LOG.info("events %s", json.dumps({"cargaId": int(exportado["cargaId"]), **resumo}))
    return 0


if __name__ == "__main__":  # pragma: no cover
    sys.exit(main())
