"""The slice of Online Retail II sent through the API, and the movements that replay it.

Reads ``ouro.fct_movimento`` by the week of ``data_original``: the weeks of ``vendas_semanais`` follow the
build date, so a load keyed on them would send everything again after every ``dbt build``.
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date
from decimal import Decimal

import duckdb

# At 10 units or less the application raises a low stock alert on every movement
SALDO_MINIMO = 11

VENDIDOS_SQL = """
with janela as (
    select cast(date_trunc('week', max(data_original)) as date) - cast(? as integer) * 7 as depois_de
    from ouro.fct_movimento
),
semanal as (
    select
        f.produto_id,
        cast(date_trunc('week', f.data_original) as date) as semana,
        coalesce(sum(f.quantidade) filter (where f.tipo_movimento = 'SAIDA'), 0) as vendida,
        coalesce(sum(f.quantidade) filter (where f.tipo_movimento = 'ENTRADA'), 0) as devolvida
    from ouro.fct_movimento as f
    cross join janela as j
    where cast(date_trunc('week', f.data_original) as date) > j.depois_de
    group by all
),
escolhidos as (
    select produto_id
    from semanal
    group by produto_id
    having sum(vendida) > 0
    order by sum(vendida) desc, produto_id
    limit ?
)
select s.produto_id, p.descricao, p.tipo_produto, p.valor_fornecedor, s.semana,
    cast(s.vendida as bigint), cast(s.devolvida as bigint)
from semanal as s
inner join escolhidos as e on e.produto_id = s.produto_id
inner join ouro.dim_produto as p on p.produto_id = s.produto_id
order by s.semana, s.produto_id
"""


@dataclass(frozen=True)
class Produto:
    codigo: str
    descricao: str
    tipo_produto: str
    valor_fornecedor: Decimal


@dataclass(frozen=True)
class Semana:
    codigo: str
    inicio: date
    vendida: int
    devolvida: int


@dataclass(frozen=True)
class Movimento:
    sequencia: int
    codigo: str
    semana: date
    tipo: str
    # REPOSICAO is synthetic; DEVOLUCAO and VENDA come from the dataset
    motivo: str
    quantidade: int


def descricao_na_api(codigo: str, descricao: str) -> str:
    """The stock code goes in the description: the API has no field for an external reference."""
    return f"{descricao} [{codigo}]"


def ler(
    con: duckdb.DuckDBPyConnection, n_produtos: int, n_semanas: int
) -> tuple[list[Produto], list[Semana]]:
    """The best-selling products of the last weeks, and what each one sold and got back per week."""
    produtos: dict[str, Produto] = {}
    semanas = []
    for codigo, descricao, tipo, valor, semana, vendida, devolvida in con.execute(
        VENDIDOS_SQL, [n_semanas, n_produtos]
    ).fetchall():
        produtos[codigo] = Produto(codigo, descricao_na_api(codigo, descricao), tipo, valor)
        semanas.append(Semana(codigo, semana, vendida, devolvida))
    if not produtos:
        raise ValueError("ouro.fct_movimento has no sale in the requested weeks")
    return sorted(produtos.values(), key=lambda p: p.codigo), semanas


def planejar(semanas: Iterable[Semana]) -> list[Movimento]:
    """Week by week: synthetic replenishment first, then the returns, then the sales.

    The replenishment keeps the stock at SALDO_MINIMO or more after every single movement, so no SAIDA is
    refused and no alert is raised.
    """
    por_semana: dict[date, list[Semana]] = {}
    for item in semanas:
        por_semana.setdefault(item.inicio, []).append(item)

    saldo: dict[str, int] = {}
    linhas: list[tuple[str, date, str, str, int]] = []
    for semana, itens in sorted(por_semana.items()):
        itens = sorted(itens, key=lambda i: i.codigo)
        reposicoes, devolucoes, vendas = [], [], []
        for item in itens:
            atual = saldo.get(item.codigo, 0)
            falta = SALDO_MINIMO - atual
            reposicao = max(0, falta, falta + item.vendida - item.devolvida)
            saldo[item.codigo] = atual + reposicao + item.devolvida - item.vendida
            reposicoes.append((item.codigo, semana, "ENTRADA", "REPOSICAO", reposicao))
            devolucoes.append((item.codigo, semana, "ENTRADA", "DEVOLUCAO", item.devolvida))
            vendas.append((item.codigo, semana, "SAIDA", "VENDA", item.vendida))
        linhas += [linha for linha in reposicoes + devolucoes + vendas if linha[4] > 0]
    return [Movimento(sequencia, *linha) for sequencia, linha in enumerate(linhas, start=1)]
