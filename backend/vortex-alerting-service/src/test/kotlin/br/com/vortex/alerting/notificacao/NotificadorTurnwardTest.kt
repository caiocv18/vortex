package br.com.vortex.alerting.notificacao

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.Notificacao
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Limit
import org.springframework.web.client.RestClient
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Against a real HTTP server on a free port, answering what the test tells it to, in order. */
class NotificadorTurnwardTest {
    private val agora = Instant.parse("2026-12-21T21:00:00Z")
    private val alertas = mockk<AlertaEstoqueRepository>(relaxed = true)
    private val corpos = mutableListOf<String>()
    private var servidor: HttpServer? = null

    @AfterEach
    fun parar() {
        servidor?.stop(0)
    }

    private fun alerta(id: Long) = AlertaEstoque(id, 7, "Caneta", 3, 10, NivelAlerta.ABAIXO_DO_MINIMO, agora.minusSeconds(60), id = id)

    private fun notificador(url: String) =
        NotificadorTurnward(
            alertas,
            AlertingProperties(webhook = AlertingProperties.Webhook(url = url, lote = 5)),
            RestClient.builder(),
            Clock.fixed(agora, ZoneOffset.UTC),
        )

    private fun turnward(vararg status: Int): String {
        val respostas = ArrayDeque(status.toList())
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/webhooks/alertmanager") { troca ->
            corpos += troca.requestBody.readAllBytes().decodeToString()
            troca.sendResponseHeaders(respostas.removeFirst(), -1)
            troca.close()
        }
        http.start()
        servidor = http
        return "http://127.0.0.1:${http.address.port}/webhooks/alertmanager"
    }

    private fun pendentes(vararg ids: Long) {
        every { alertas.findAllByNotificacaoOrderByIdAsc(Notificacao.PENDENTE, Limit.of(5)) } returns ids.map(::alerta)
    }

    @Test
    fun `aceito vira enviado e 400 vira recusado, sem parar a rodada`() {
        pendentes(1, 2, 3)

        notificador(turnward(202, 400, 200)).enviarPendentes()

        verifyOrder {
            alertas.marcarNotificacao(1, Notificacao.ENVIADA, agora)
            alertas.marcarNotificacao(2, Notificacao.RECUSADA, agora)
            alertas.marcarNotificacao(3, Notificacao.ENVIADA, agora)
        }
        assertEquals(3, corpos.size)
        assertTrue(corpos.first().contains(""""alertname":"EstoqueBaixo""""))
        assertTrue(corpos.first().contains(""""startsAt":"2026-12-21T20:59:00Z""""))
    }

    @Test
    fun `erro do servidor para a rodada e deixa o alerta pendente para a próxima`() {
        pendentes(1, 2)
        val notificador = notificador(turnward(503, 503, 202, 202))

        notificador.enviarPendentes()
        notificador.enviarPendentes()
        verify(exactly = 0) { alertas.marcarNotificacao(any(), any(), any()) }

        notificador.enviarPendentes()
        verify { alertas.marcarNotificacao(1, Notificacao.ENVIADA, agora) }
        verify { alertas.marcarNotificacao(2, Notificacao.ENVIADA, agora) }
        assertEquals(4, corpos.size)
    }

    @Test
    fun `outro 4xx também é final, mas 408 e 429 voltam para a fila`() {
        pendentes(1)
        val notificador = notificador(turnward(429, 408, 404))

        notificador.enviarPendentes()
        notificador.enviarPendentes()
        verify(exactly = 0) { alertas.marcarNotificacao(any(), any(), any()) }

        notificador.enviarPendentes()
        verify { alertas.marcarNotificacao(1, Notificacao.RECUSADA, agora) }
    }

    @Test
    fun `redirecionamento não conta como entregue`() {
        pendentes(1)

        notificador(turnward(301)).enviarPendentes()

        assertEquals(1, corpos.size)
        verify(exactly = 0) { alertas.marcarNotificacao(any(), any(), any()) }
    }

    @Test
    fun `webhook fora do ar não marca nada`() {
        pendentes(1)
        val porta = ServerSocket(0).use { it.localPort }

        notificador("http://127.0.0.1:$porta/webhooks/alertmanager").enviarPendentes()

        verify(exactly = 0) { alertas.marcarNotificacao(any(), any(), any()) }
    }
}
