"""The load's ledger, schema ``carga`` of the DuckDB warehouse.

Opening a load freezes its whole plan here, so a later ``dbt build`` never changes it. A movement goes
PLANEJADO, PENDENTE (committed before the POST) and ENVIADO (with the id of the 201): after a crash, at
most one movement is PENDENTE, and it is the only one whose fate the API has to tell.
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass

import duckdb

from vortex_common.recorte import Movimento, Produto

PLANEJADO = "PLANEJADO"
PENDENTE = "PENDENTE"
ENVIADO = "ENVIADO"

ESQUEMA_SQL = """
create schema if not exists carga;
create table if not exists carga.carga (
    carga_id integer primary key,
    n_produtos integer not null,
    n_semanas integer not null,
    aberta_em timestamptz not null default current_timestamp,
    encerrada_em timestamptz
);
create table if not exists carga.produto (
    carga_id integer not null,
    codigo varchar not null,
    descricao varchar not null,
    tipo_produto varchar not null,
    valor_fornecedor decimal(12, 2) not null,
    produto_id bigint,
    primary key (carga_id, codigo)
);
create table if not exists carga.movimento (
    carga_id integer not null,
    sequencia integer not null,
    codigo varchar not null,
    semana date not null,
    tipo varchar not null,
    motivo varchar not null,
    quantidade integer not null,
    status varchar not null,
    pendente_em timestamptz,
    movimento_id bigint,
    primary key (carga_id, sequencia)
);
"""


@dataclass(frozen=True)
class Carga:
    carga_id: int
    n_produtos: int
    n_semanas: int


@dataclass(frozen=True)
class Enviado:
    movimento_id: int
    produto_id: int
    tipo: str
    quantidade: int


class Registro:
    def __init__(self, con: duckdb.DuckDBPyConnection) -> None:
        self._con = con
        con.execute(ESQUEMA_SQL)

    def aberta(self) -> Carga | None:
        linha = self._con.execute(
            "select carga_id, n_produtos, n_semanas from carga.carga where encerrada_em is null"
        ).fetchone()
        return Carga(*linha) if linha else None

    def abrir(
        self,
        n_produtos: int,
        n_semanas: int,
        produtos: Iterable[Produto],
        movimentos: Iterable[Movimento],
    ) -> Carga:
        """Closes the open load, if any, and freezes a new one, all or nothing."""
        self._con.begin()
        try:
            self._con.execute(
                "update carga.carga set encerrada_em = current_timestamp where encerrada_em is null"
            )
            carga_id = self._con.execute(
                "insert into carga.carga (carga_id, n_produtos, n_semanas)"
                " select coalesce(max(carga_id), 0) + 1, ?, ? from carga.carga returning carga_id",
                [n_produtos, n_semanas],
            ).fetchall()[0][0]
            self._con.executemany(
                "insert into carga.produto values (?, ?, ?, ?, ?, null)",
                [[carga_id, p.codigo, p.descricao, p.tipo_produto, p.valor_fornecedor] for p in produtos],
            )
            self._con.executemany(
                "insert into carga.movimento values (?, ?, ?, ?, ?, ?, ?, ?, null, null)",
                [
                    [carga_id, m.sequencia, m.codigo, m.semana, m.tipo, m.motivo, m.quantidade, PLANEJADO]
                    for m in movimentos
                ],
            )
            self._con.commit()
        except BaseException:
            self._con.rollback()
            raise
        return Carga(carga_id, n_produtos, n_semanas)

    def produtos(self, carga_id: int) -> list[tuple[Produto, int | None]]:
        """The products of the load, each with its id in the API once it has one."""
        return [
            (Produto(*linha[:4]), linha[4])
            for linha in self._con.execute(
                "select codigo, descricao, tipo_produto, valor_fornecedor, produto_id"
                " from carga.produto where carga_id = ? order by codigo",
                [carga_id],
            ).fetchall()
        ]

    def gravar_produto(self, carga_id: int, codigo: str, produto_id: int) -> None:
        self._con.execute(
            "update carga.produto set produto_id = ? where carga_id = ? and codigo = ?",
            [produto_id, carga_id, codigo],
        )

    def a_enviar(self, carga_id: int) -> list[tuple[Movimento, str]]:
        """What is not ENVIADO yet, in order, each with its status."""
        return [
            (Movimento(*linha[:6]), linha[6])
            for linha in self._con.execute(
                "select sequencia, codigo, semana, tipo, motivo, quantidade, status"
                " from carga.movimento where carga_id = ? and status <> ? order by sequencia",
                [carga_id, ENVIADO],
            ).fetchall()
        ]

    def marcar_pendente(self, carga_id: int, sequencia: int) -> None:
        self._con.execute(
            "update carga.movimento set status = ?, pendente_em = current_timestamp"
            " where carga_id = ? and sequencia = ?",
            [PENDENTE, carga_id, sequencia],
        )

    def segundos_pendente(self, carga_id: int, sequencia: int) -> float:
        """How long ago the POST of a PENDENTE movement may have left."""
        return self._con.execute(
            "select epoch(current_timestamp) - epoch(pendente_em)"
            " from carga.movimento where carga_id = ? and sequencia = ?",
            [carga_id, sequencia],
        ).fetchall()[0][0]

    def marcar_enviado(self, carga_id: int, sequencia: int, movimento_id: int) -> None:
        self._con.execute(
            "update carga.movimento set status = ?, movimento_id = ? where carga_id = ? and sequencia = ?",
            [ENVIADO, movimento_id, carga_id, sequencia],
        )

    def aberta_em_ms(self, carga_id: int) -> int:
        return self._con.execute(
            "select epoch_ms(aberta_em) from carga.carga where carga_id = ?", [carga_id]
        ).fetchall()[0][0]

    def enviados(self, carga_id: int) -> list[Enviado]:
        return [
            Enviado(*linha)
            for linha in self._con.execute(
                "select m.movimento_id, p.produto_id, m.tipo, m.quantidade"
                " from carga.movimento as m inner join carga.produto as p using (carga_id, codigo)"
                " where m.carga_id = ? and m.status = ? order by m.sequencia",
                [carga_id, ENVIADO],
            ).fetchall()
        ]
