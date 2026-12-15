from datetime import date
from decimal import Decimal

import pytest
from conftest import VENDAS, criar_ouro

from vortex_common import recorte
from vortex_common.recorte import Produto, Semana

S1, S2 = date(2011, 11, 28), date(2011, 12, 5)


def test_reads_the_last_weeks_of_the_best_sellers(con):
    produtos, semanas = recorte.ler(con, 2, 2)
    assert produtos == [
        Produto("A1", "ITEM A1 [A1]", "Decoração", Decimal("1.23")),
        Produto("B2", "ITEM B2 [B2]", "OUTROS", Decimal("1.23")),
    ]
    assert semanas == [
        Semana("A1", S1, 5, 40),
        Semana("B2", S1, 12, 0),
        Semana("A1", S2, 50, 0),
        Semana("B2", S2, 0, 2),
    ]


def test_a_product_that_only_came_back_stays_out(con):
    produtos, _ = recorte.ler(con, 200, 2)
    assert [p.codigo for p in produtos] == ["A1", "B2", "C3"]


def test_a_tie_is_broken_by_the_code(con):
    criar_ouro(con, [("B2", 0, "SAIDA", 5), ("A1", 0, "SAIDA", 5)])
    assert [p.codigo for p in recorte.ler(con, 1, 1)[0]] == ["A1"]


def test_an_empty_slice_fails(con):
    criar_ouro(con, [v for v in VENDAS if v[2] == "ENTRADA"])
    with pytest.raises(ValueError, match="no sale"):
        recorte.ler(con, 200, 8)


def test_plan_order_and_replenishment():
    plano = recorte.planejar([Semana("B2", S1, 12, 0), Semana("A1", S2, 50, 0), Semana("A1", S1, 5, 40)])
    assert [(m.sequencia, m.codigo, m.semana, m.tipo, m.motivo, m.quantidade) for m in plano] == [
        # 40 came back and 5 left: the returns cover the sale, 11 only lift the stock above the alert
        (1, "A1", S1, "ENTRADA", "REPOSICAO", 11),
        (2, "B2", S1, "ENTRADA", "REPOSICAO", 23),
        (3, "A1", S1, "ENTRADA", "DEVOLUCAO", 40),
        (4, "A1", S1, "SAIDA", "VENDA", 5),
        (5, "B2", S1, "SAIDA", "VENDA", 12),
        # 46 left from the week before
        (6, "A1", S2, "ENTRADA", "REPOSICAO", 15),
        (7, "A1", S2, "SAIDA", "VENDA", 50),
    ]


def test_no_movement_leaves_the_stock_at_the_alert_threshold(con):
    _, semanas = recorte.ler(con, 200, 3)
    saldo = {}
    for m in recorte.planejar(semanas):
        saldo[m.codigo] = saldo.get(m.codigo, 0) + (m.quantidade if m.tipo == "ENTRADA" else -m.quantidade)
        assert saldo[m.codigo] > 10, m
