import json
import logging
import time

import duckdb
import pytest
import requests
from conftest import AUTH, SENHA, USUARIO, VENDAS, VortexFalso, criar_ouro

from vortex_common import carga as modulo
from vortex_common import recorte
from vortex_common.carga import CargaError, CargaRetail, main
from vortex_common.registro import Registro
from vortex_common.vortex_client import RespostaRecusada, ResultadoIncerto

MOVIMENTOS = "/api/movimentos"
PRODUTOS = "/api/produtos"


class Queda(BaseException):
    """The process dies: nothing of the load may catch it."""


@pytest.fixture
def rodar(con, novo_cliente):
    def executar(n_produtos=200, n_semanas=2, dormir=lambda segundos: None):
        return CargaRetail(novo_cliente(), con, dormir=dormir).executar(n_produtos, n_semanas)

    return executar


def _na_chamada(numero, caminho, acao):
    """Runs acao on the nth POST to caminho."""
    vistos = [0]

    def gancho(metodo, chamado):
        if (metodo, chamado) == ("POST", caminho):
            vistos[0] += 1
            if vistos[0] == numero:
                acao()

    return gancho


def _levantar(erro):
    def acao():
        raise erro

    return acao


def _chaves(api):
    return sorted((m["produtoId"], m["tipoMovimentacao"], m["quantidadeMovimentada"]) for m in api.movimentos)


@pytest.fixture
def sem_falha(warehouse, tmp_path):
    """What an uninterrupted load leaves in the API."""
    api = VortexFalso()
    sessao = requests.Session()
    sessao.mount("http://", api)
    cliente = modulo.VortexClient("http://app:8080", AUTH, USUARIO, SENHA, sessao=sessao)
    with duckdb.connect(str(tmp_path / "other.duckdb")) as con:
        criar_ouro(con, VENDAS)
        CargaRetail(cliente, con, dormir=lambda segundos: None).executar(200, 2)
    return _chaves(api)


def test_first_load(api, rodar):
    resumo = rodar()
    assert resumo == {
        "cargaId": 1,
        "produtos": 3,
        "movimentos": 10,
        "porTipo": {"ENTRADA": 6, "SAIDA": 4},
        # 3 products, 1 type (Decoração comes with the seed) and 10 movements
        "posts": 14,
    }
    assert [p["descricao"] for p in api.produtos[1:]] == ["ITEM A1 [A1]", "ITEM B2 [B2]", "ITEM C3 [C3]"]
    assert api.menor_saldo > 10
    assert api.posts("/api/auth/login") == 1


def test_second_run_posts_nothing(api, rodar):
    rodar()
    antes = len(api.movimentos)
    assert rodar()["posts"] == 0
    assert len(api.movimentos) == antes


def test_a_new_dbt_build_does_not_change_an_open_load(api, con, rodar):
    rodar()
    criar_ouro(con, [("Z9", 0, "SAIDA", 999)])
    assert rodar()["posts"] == 0


@pytest.mark.parametrize("numero", range(1, 11))
def test_a_crash_after_the_201_duplicates_nothing(api, rodar, sem_falha, numero):
    api.depois = _na_chamada(numero, MOVIMENTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.depois = lambda metodo, caminho: None
    assert rodar()["movimentos"] == 10
    assert _chaves(api) == sem_falha


@pytest.mark.parametrize("numero", range(1, 11))
def test_a_crash_before_the_post_is_recorded_loses_nothing(api, rodar, sem_falha, numero):
    api.antes = _na_chamada(numero, MOVIMENTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.antes = lambda metodo, caminho: None
    assert rodar()["movimentos"] == 10
    assert _chaves(api) == sem_falha


@pytest.mark.parametrize("numero", [1, 2, 3])
def test_a_crash_while_creating_products_duplicates_none(api, rodar, sem_falha, numero):
    api.depois = _na_chamada(numero, PRODUTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.depois = lambda metodo, caminho: None
    rodar()
    assert len(api.produtos) == 4
    assert _chaves(api) == sem_falha


def test_a_timeout_stops_the_load_and_the_next_run_finds_the_movement(api, rodar, sem_falha):
    api.depois = _na_chamada(4, MOVIMENTOS, _levantar(requests.Timeout()))
    with pytest.raises(ResultadoIncerto):
        rodar()
    api.depois = lambda metodo, caminho: None
    rodar()
    assert _chaves(api) == sem_falha


def test_a_post_still_committing_is_found_on_the_second_look(api, rodar, sem_falha):
    api.depois = _na_chamada(4, MOVIMENTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.depois = lambda metodo, caminho: None
    atrasado = api.movimentos.pop()

    def dormir(segundos):
        if segundos:
            api.movimentos.append(atrasado)

    rodar(dormir=dormir)
    assert _chaves(api) == sem_falha


def _pendente(con, registrados):
    """Load 1 of one product (id 2), with some movements sent and the next one PENDENTE.

    Both weeks sell 5 units, so the two SAIDAs are alike, as they often are in the dataset.
    """
    criar_ouro(con, [("A1", 1, "SAIDA", 5), ("A1", 0, "SAIDA", 5)])
    registro = Registro(con)
    produtos, semanas = recorte.ler(con, 200, 2)
    registro.abrir(200, 2, produtos, recorte.planejar(semanas))
    registro.gravar_produto(1, "A1", 2)
    for movimento_id, sequencia in registrados:
        registro.marcar_enviado(1, sequencia, movimento_id)
    registro.marcar_pendente(1, len(registrados) + 1)


def _na_api(api, estoque, *movimentos):
    api.produtos.append(
        {**api.produtos[0], "id": 2, "descricao": "ITEM A1 [A1]", "quantidadeEmEstoque": estoque}
    )
    for movimento_id, tipo, quantidade in movimentos:
        api.movimentos.append(
            {
                "id": movimento_id,
                "produtoId": 2,
                "tipoMovimentacao": tipo,
                "quantidadeMovimentada": quantidade,
            }
        )


def test_an_equal_movement_already_registered_is_not_the_pending_one(api, con, rodar):
    # Plan: ENTRADA 16, SAIDA 5, ENTRADA 5, SAIDA 5; the last one never reached the API
    _na_api(api, 16, (2, "ENTRADA", 16), (3, "SAIDA", 5), (4, "ENTRADA", 5))
    _pendente(con, [(2, 1), (3, 2), (4, 3)])
    assert rodar()["posts"] == 1
    assert [m.movimento_id for m in Registro(con).enviados(1)] == [2, 3, 4, 5]


def test_an_unregistered_movement_of_another_type_or_quantity_is_not_the_pending_one(api, con, rodar):
    _na_api(
        api, 16, (2, "ENTRADA", 16), (3, "SAIDA", 5), (4, "ENTRADA", 5), (8, "ENTRADA", 5), (9, "SAIDA", 6)
    )
    _pendente(con, [(2, 1), (3, 2), (4, 3)])
    # The two strangers fail the check later, but the pending movement was sent instead of taking their ids
    with pytest.raises(CargaError, match="0 movements only in the ledger and 2 only in the API"):
        rodar()
    assert Registro(con).enviados(1)[-1].movimento_id == 10


@pytest.mark.parametrize(("idade", "espera"), [(0, 90), (30, 60), (500, 0), (-500, 90)])
def test_waits_out_the_time_the_api_may_hold_the_movement(api, con, rodar, idade, espera):
    _na_api(api, 0)
    _pendente(con, [])
    con.execute("update carga.movimento set pendente_em = pendente_em - to_seconds(?)", [idade])
    esperas = []
    rodar(dormir=esperas.append)
    assert esperas == [pytest.approx(espera, abs=2)]


def test_a_resent_movement_restarts_the_wait(api, con, rodar):
    _na_api(api, 0)
    _pendente(con, [])
    con.execute("update carga.movimento set pendente_em = pendente_em - interval 1 hour")
    api.antes = _na_chamada(1, MOVIMENTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    assert Registro(con).segundos_pendente(1, 1) < 60


def test_a_product_still_committing_is_not_created_twice(api, rodar, sem_falha):
    api.depois = _na_chamada(2, PRODUTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.depois = lambda metodo, caminho: None
    atrasado = [api.produtos.pop()]

    def dormir(segundos):
        if atrasado:
            api.produtos.append(atrasado.pop())

    rodar(dormir=dormir)
    assert len(api.produtos) == 4
    assert _chaves(api) == sem_falha


def test_a_database_recreated_while_creating_products_fails(api, rodar):
    api.antes = _na_chamada(2, PRODUTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.antes = lambda metodo, caminho: None
    with pytest.raises(CargaError, match="missing or changed"):
        rodar(dormir=lambda segundos: api.reiniciar())


def test_two_candidates_for_the_pending_movement_fail(api, rodar):
    api.depois = _na_chamada(1, MOVIMENTOS, _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.depois = lambda metodo, caminho: None
    api.movimentos.append({**api.movimentos[-1], "id": 99})
    with pytest.raises(CargaError, match="matches 2"):
        rodar()


def test_a_refused_movement_is_not_marked_as_sent(api, con, rodar):
    def esvaziar():
        for produto in api.produtos:
            produto["quantidadeEmEstoque"] = 0

    # The 4th movement is the first SAIDA of the plan, refused once the stock is gone
    api.antes = _na_chamada(4, MOVIMENTOS, esvaziar)
    with pytest.raises(RespostaRecusada, match="ESTOQUE_INSUFICIENTE"):
        rodar()
    assert Registro(con).a_enviar(1)[0][1] == "PENDENTE"
    assert len(Registro(con).enviados(1)) == 3


def test_a_recreated_database_opens_a_new_load(api, con, rodar):
    rodar()
    api.reiniciar()
    resumo = rodar()
    assert (resumo["cargaId"], resumo["posts"]) == (2, 14)
    assert Registro(con).aberta().carga_id == 2
    assert len(Registro(con).enviados(1)) == 10


def test_a_partly_missing_load_fails(api, rodar):
    rodar()
    api.produtos = [p for p in api.produtos if p["id"] != 2]
    api.movimentos = [m for m in api.movimentos if m["produtoId"] != 2]
    with pytest.raises(CargaError, match="1 products of load 1 are missing"):
        rodar()


def test_a_lost_warehouse_fails_instead_of_loading_twice(con, rodar):
    rodar()
    con.execute("drop schema carga cascade")
    with pytest.raises(CargaError, match="3 products of a load that this warehouse does not know"):
        rodar()


def test_other_parameters_on_an_open_load_fail(rodar):
    rodar()
    with pytest.raises(CargaError, match="n_produtos=200 and n_semanas=2"):
        rodar(n_produtos=1)


def test_a_load_that_sent_nothing_gives_way_to_other_parameters(api, con, rodar):
    api.antes = _na_chamada(1, "/api/tipos-produto", _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.antes = lambda metodo, caminho: None
    assert Registro(con).aberta().carga_id == 1
    assert rodar(n_produtos=1)["cargaId"] == 2


def test_a_load_that_sent_nothing_is_resumed(api, rodar):
    api.antes = _na_chamada(1, "/api/tipos-produto", _levantar(Queda()))
    with pytest.raises(Queda):
        rodar()
    api.antes = lambda metodo, caminho: None
    assert rodar()["cargaId"] == 1


def test_two_products_with_the_same_description_fail(api, rodar):
    def duplicar():
        api.produtos += [{**api.produtos[0], "id": i, "descricao": "ITEM A1 [A1]"} for i in (50, 51)]
        raise Queda

    api.antes = _na_chamada(1, PRODUTOS, duplicar)
    with pytest.raises(Queda):
        rodar()
    api.antes = lambda metodo, caminho: None
    with pytest.raises(CargaError, match="2 products named"):
        rodar()


def test_a_movement_made_outside_the_load_fails_the_check(api, rodar):
    rodar()
    api.movimentos.append({**api.movimentos[-1], "id": 99})
    with pytest.raises(CargaError, match="0 movements only in the ledger and 1 only in the API"):
        rodar()


def test_a_movement_of_another_product_does_not_matter(api, rodar):
    rodar()
    api.movimentos.append({**api.movimentos[0], "id": 99})
    api.produtos.append({**api.produtos[0], "id": 98, "descricao": "Vaso [azul] novo"})
    assert rodar()["movimentos"] == 10


def test_a_wrong_stock_fails_the_check(api, rodar):
    rodar()
    api.produtos[-1]["quantidadeEmEstoque"] += 1
    with pytest.raises(CargaError, match="stock differs"):
        rodar()


def test_opening_a_load_is_all_or_nothing(con):
    registro = Registro(con)
    with pytest.raises(AttributeError):
        registro.abrir(1, 1, [None], [])
    assert registro.aberta() is None
    assert con.execute("select count(*) from carga.carga").fetchone() == (0,)


def test_reports_progress(rodar, caplog, monkeypatch):
    monkeypatch.setattr(modulo, "PROGRESSO_A_CADA", 4)
    with caplog.at_level(logging.INFO, logger="retail_carga"):
        rodar()
    assert "4 of 10 movements sent" in caplog.text
    assert "8 of 10 movements sent" in caplog.text


@pytest.fixture
def ambiente(warehouse, tmp_path):
    return {
        "VORTEX_BASE_URL": "http://app:8080",
        "VORTEX_AUTH_URL": AUTH,
        "RETAIL_LOADER_USER": USUARIO,
        "RETAIL_LOADER_PASSWORD": SENHA,
        "VORTEX_DW_PATH": str(warehouse),
        "RETAIL_N_PRODUTOS": "200",
        "RETAIL_N_SEMANAS": "2",
        "RETAIL_EXPORT_PATH": str(tmp_path / "artifacts" / "movimentos.json"),
    }


def test_main_loads_exports_and_frees_the_warehouse(api, ambiente, novo_cliente, monkeypatch):
    monkeypatch.setattr(modulo, "VortexClient", lambda *args: novo_cliente())
    monkeypatch.setattr(modulo, "ESPERA_SEGUNDOS", 0)
    assert main(ambiente) == 0
    with open(ambiente["RETAIL_EXPORT_PATH"], encoding="utf-8") as arquivo:
        exportado = json.load(arquivo)
    assert exportado["cargaId"] == 1
    assert 0 <= time.time() * 1000 - exportado["abertaEmMs"] < 60_000
    campos = ("id", "produtoId", "tipoMovimentacao", "quantidadeMovimentada")
    assert [tuple(m.values()) for m in exportado["movimentos"]] == [
        tuple(m[c] for c in campos) for m in api.movimentos[1:]
    ]
    duckdb.connect(ambiente["VORTEX_DW_PATH"], read_only=True).close()


@pytest.mark.parametrize("ausente", ["RETAIL_LOADER_USER", "RETAIL_LOADER_PASSWORD"])
def test_main_without_credentials(ambiente, ausente):
    assert main({**ambiente, ausente: ""}) == 1


def test_main_without_a_warehouse(ambiente, tmp_path):
    ausente = tmp_path / "absent.duckdb"
    assert main({**ambiente, "VORTEX_DW_PATH": str(ausente)}) == 1
    assert not ausente.exists()
