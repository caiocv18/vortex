"""Client of the Vortex API: one login per run, refresh in memory, and no blind repeat of a write.

The API takes an ``Idempotency-Key`` for a movement only, not for a type or a product, and this client does
not send it: a POST whose answer was lost may or may not have been recorded. The client never repeats it: it
raises ``ResultadoIncerto`` and the caller looks for the record first.
Tokens and the password stay in memory and never reach a message or a log.
"""

from __future__ import annotations

import time
from collections.abc import Callable
from typing import Any

import requests

TIMEOUT_SEGUNDOS = 30
# A movement is recorded only after the API's Kafka producer answers, and with the broker away that call
# blocks for 60 s (max.block.ms): wait longer than that for the 201
TIMEOUT_POST_SEGUNDOS = 90
TENTATIVAS_GET = 3
# The access token lasts 15 minutes; refresh a little before
FOLGA_TOKEN_SEGUNDOS = 60
# The API serves a larger size as 100 (max-page-size)
TAMANHO_PAGINA = 100


class VortexError(RuntimeError):
    """The API could not be used."""


class RespostaRecusada(VortexError):
    """The API refused the request (4xx): nothing was recorded."""

    def __init__(self, metodo: str, url: str, status: int, codigo: str | None) -> None:
        super().__init__(f"{metodo} {url} answered {status} ({codigo or 'no errorCode'})")
        self.status = status
        self.codigo = codigo


class ResultadoIncerto(VortexError):
    """A POST ended without a usable answer: the record may exist."""


class VortexClient:
    def __init__(
        self,
        base_url: str,
        auth_url: str,
        usuario: str,
        senha: str,
        *,
        sessao: requests.Session | None = None,
        relogio: Callable[[], float] = time.monotonic,
        dormir: Callable[[float], None] = time.sleep,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._auth_url = auth_url.rstrip("/")
        self._usuario = usuario
        self._senha = senha
        self._sessao = sessao or requests.Session()
        # No proxy and no .netrc from the environment: a .netrc entry would replace the Bearer token
        self._sessao.trust_env = False
        self._relogio = relogio
        self._dormir = dormir
        self._access: str | None = None
        self._refresh: str | None = None
        self._vence_em = 0.0
        self.posts = 0

    def listar(self, caminho: str, **filtros: Any) -> list[dict[str, Any]]:
        """Every page of a paged list, by ascending id."""
        itens: list[dict[str, Any]] = []
        pagina = 0
        while True:
            corpo = self.obter(caminho, **filtros, page=pagina, size=TAMANHO_PAGINA, sort="id,asc")
            itens.extend(corpo["content"])
            pagina += 1
            if pagina >= corpo["page"]["totalPages"]:
                return itens

    def obter(self, caminho: str, **parametros: Any) -> Any:
        """GET, repeated on a network failure or a 5xx."""
        url = self._base_url + caminho
        for tentativa in range(1, TENTATIVAS_GET + 1):
            try:
                resposta = self._autenticado("GET", url, params=parametros, timeout=TIMEOUT_SEGUNDOS)
                if resposta.status_code < 500:
                    return self._corpo(resposta, "GET", url)
                falha = f"status {resposta.status_code}"
            except requests.RequestException as erro:
                falha = type(erro).__name__
            if tentativa < TENTATIVAS_GET:
                self._dormir(2 ** (tentativa - 1))
        raise VortexError(f"GET {url} failed {TENTATIVAS_GET} times, last one: {falha}")

    def criar(self, caminho: str, corpo: dict[str, Any]) -> int:
        """POST, sent once. Returns the id of the 201, or raises ``ResultadoIncerto``."""
        url = self._base_url + caminho
        # A failure here is about the token: the POST itself has not left yet
        self._garantir_token()
        self.posts += 1
        try:
            resposta = self._autenticado("POST", url, json=corpo, timeout=TIMEOUT_POST_SEGUNDOS)
        except requests.RequestException as erro:
            raise ResultadoIncerto(f"POST {url} ended in {type(erro).__name__}") from None
        if resposta.status_code >= 500:
            raise ResultadoIncerto(f"POST {url} answered {resposta.status_code}")
        try:
            identificador = self._corpo(resposta, "POST", url)["id"]
        except (ValueError, KeyError, TypeError):
            identificador = None
        # The asynchronous SQS mode answers 201 without an id
        if not isinstance(identificador, int):
            raise ResultadoIncerto(f"POST {url} answered {resposta.status_code} without an id")
        return identificador

    def _autenticado(self, metodo: str, url: str, **opcoes: Any) -> requests.Response:
        self._garantir_token()
        resposta = self._enviar(metodo, url, **opcoes)
        if resposta.status_code == 401:
            # The security filter refused it before any controller ran, so repeating is safe, POST included
            self._renovar()
            resposta = self._enviar(metodo, url, **opcoes)
        return resposta

    def _enviar(self, metodo: str, url: str, **opcoes: Any) -> requests.Response:
        return self._sessao.request(
            metodo,
            url,
            headers={"Authorization": f"Bearer {self._access}"},
            allow_redirects=False,
            **opcoes,
        )

    def _garantir_token(self) -> None:
        if self._access is None:
            # Once and never repeated: five failures in 15 minutes block the account, also with a 401
            self._autenticar("/api/auth/login", {"identifier": self._usuario, "password": self._senha})
        elif self._relogio() >= self._vence_em:
            self._renovar()

    def _renovar(self) -> None:
        self._autenticar("/api/auth/refresh", {"refreshToken": self._refresh})

    def _autenticar(self, caminho: str, corpo: dict[str, Any]) -> None:
        url = self._auth_url + caminho
        try:
            resposta = self._sessao.post(url, json=corpo, timeout=TIMEOUT_SEGUNDOS, allow_redirects=False)
        except requests.RequestException as erro:
            raise VortexError(f"POST {url} ended in {type(erro).__name__}") from None
        if resposta.status_code != 200:
            raise VortexError(f"POST {url} answered {resposta.status_code}")
        dados = resposta.json()["data"]
        self._access = dados["accessToken"]
        self._refresh = dados["refreshToken"]
        self._vence_em = self._relogio() + dados["expiresIn"] - FOLGA_TOKEN_SEGUNDOS

    @staticmethod
    def _corpo(resposta: requests.Response, metodo: str, url: str) -> Any:
        if 200 <= resposta.status_code < 300:
            return resposta.json()
        try:
            codigo = resposta.json().get("errorCode")
        except (ValueError, AttributeError):
            codigo = None
        raise RespostaRecusada(metodo, url, resposta.status_code, codigo)
