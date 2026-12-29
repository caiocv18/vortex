import pytest
import requests
from conftest import SENHA

from vortex_common.vortex_client import RespostaRecusada, ResultadoIncerto, VortexClient, VortexError

LOGIN = "/api/auth/login"
REFRESH = "/api/auth/refresh"
MOVIMENTO = {"tipoMovimentacao": "ENTRADA", "quantidadeMovimentada": 1, "produtoId": 1}


def _levantar(erro, *, metodo="POST", caminho="/api/movimentos", vezes=99):
    restantes = [erro] * vezes

    def falha(m, c):
        if (m, c) == (metodo, caminho) and restantes:
            raise restantes.pop()

    return falha


def test_one_login_serves_every_request(api, novo_cliente):
    cliente = novo_cliente()
    cliente.obter("/api/tipos-produto")
    assert cliente.criar("/api/movimentos", MOVIMENTO) == 2
    assert api.posts(LOGIN) == 1
    assert api.posts(REFRESH) == 0
    assert cliente.posts == 1


def test_refreshes_before_the_token_expires(api, novo_cliente):
    agora = [0.0]
    cliente = novo_cliente(relogio=lambda: agora[0])
    cliente.obter("/api/tipos-produto")
    agora[0] = 839
    cliente.obter("/api/tipos-produto")
    assert api.posts(REFRESH) == 0
    agora[0] = 840
    cliente.obter("/api/tipos-produto")
    assert (api.posts(LOGIN), api.posts(REFRESH)) == (1, 1)
    assert api.cabecalhos[-1]["Authorization"] == "Bearer access-2"
    # Renewing again only works with the refresh token of the last answer
    agora[0] = 1680
    cliente.obter("/api/tipos-produto")
    assert (api.posts(LOGIN), api.posts(REFRESH)) == (1, 2)
    assert api.cabecalhos[-1]["Authorization"] == "Bearer access-3"


def test_a_401_in_the_middle_refreshes_and_posts_once(api, novo_cliente):
    cliente = novo_cliente()
    cliente.obter("/api/tipos-produto")
    api.validos = set()
    assert cliente.criar("/api/movimentos", MOVIMENTO) == 2
    assert len(api.movimentos) == 2
    assert (api.posts(LOGIN), api.posts(REFRESH)) == (1, 1)


def test_a_second_401_is_a_refusal(api, novo_cliente):
    api.antes = lambda metodo, caminho: (401, "") if caminho == "/api/movimentos" else None
    cliente = novo_cliente()
    with pytest.raises(RespostaRecusada) as erro:
        cliente.criar("/api/movimentos", MOVIMENTO)
    assert (erro.value.status, erro.value.codigo) == (401, None)


def test_a_wrong_password_is_tried_once_and_never_printed(api):
    sessao = requests.Session()
    sessao.mount("http://", api)
    cliente = VortexClient("http://app:8080", "http://auth:8081", "retail-loader", "wrong-one", sessao=sessao)
    with pytest.raises(VortexError, match="answered 401") as erro:
        cliente.obter("/api/tipos-produto")
    assert "wrong-one" not in str(erro.value)
    assert api.posts(LOGIN) == 1


def test_a_login_without_an_answer_is_not_repeated(api, novo_cliente):
    api.depois = _levantar(requests.Timeout(), caminho=LOGIN)
    cliente = novo_cliente()
    with pytest.raises(VortexError, match="Timeout") as erro:
        cliente.obter("/api/tipos-produto")
    assert SENHA not in str(erro.value)
    assert api.posts(LOGIN) == 1


def test_get_survives_a_passing_failure(api, novo_cliente):
    esperas = []
    api.antes = _levantar(requests.ConnectionError(), metodo="GET", caminho="/api/tipos-produto", vezes=2)
    assert novo_cliente(dormir=esperas.append).obter("/api/tipos-produto") == api.tipos
    assert esperas == [1, 2]


def test_get_gives_up_after_three_5xx(api, novo_cliente):
    api.antes = lambda metodo, caminho: (503, "") if metodo == "GET" else None
    cliente = novo_cliente()
    with pytest.raises(VortexError, match="status 503"):
        cliente.obter("/api/tipos-produto")
    assert api.chamadas.count(("GET", "/api/tipos-produto")) == 3


@pytest.mark.parametrize("erro", [requests.Timeout(), requests.ConnectionError()])
def test_a_post_without_an_answer_is_uncertain_and_not_repeated(api, novo_cliente, erro):
    api.depois = _levantar(erro)
    cliente = novo_cliente()
    with pytest.raises(ResultadoIncerto):
        cliente.criar("/api/movimentos", MOVIMENTO)
    assert api.posts("/api/movimentos") == 1
    assert len(api.movimentos) == 2


@pytest.mark.parametrize("resposta", [(500, ""), (201, "not json"), (201, {"id": None}), (201, [])])
def test_a_post_with_an_unusable_answer_is_uncertain(api, novo_cliente, resposta):
    api.antes = lambda metodo, caminho: resposta if caminho == "/api/movimentos" else None
    cliente = novo_cliente()
    with pytest.raises(ResultadoIncerto):
        cliente.criar("/api/movimentos", MOVIMENTO)


def test_a_sale_without_stock_is_refused_with_its_code(novo_cliente):
    cliente = novo_cliente()
    with pytest.raises(RespostaRecusada, match="400 \\(ESTOQUE_INSUFICIENTE\\)"):
        cliente.criar(
            "/api/movimentos", {"tipoMovimentacao": "SAIDA", "quantidadeMovimentada": 6, "produtoId": 1}
        )


def test_lists_every_page(api, novo_cliente):
    api.movimentos = [{**api.movimentos[0], "id": i} for i in range(1, 251)]
    assert [m["id"] for m in novo_cliente().listar("/api/movimentos")] == list(range(1, 251))
