package br.com.vortex.alerting.evento

import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.Movimento
import br.com.vortex.alerting.servico.ResultadoProcessamento
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.Instant
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MovimentoSqsListenerTest {
    private val alertaService = mockk<AlertaService>()
    private val listener = MovimentoSqsListener(alertaService, JsonMapper.builder().addModule(kotlinModule()).build())

    /** What the queue holds with raw delivery: the app's event JSON, untouched by SNS. */
    private val evento =
        """
        {"eventId":"9b0f","eventType":"MOVIMENTO_ESTOQUE","movimentoId":42,"produtoId":7,"produtoDescricao":"Caneta",
         "tipoMovimentacao":"SAIDA","quantidadeMovimentada":9,"estoqueAnterior":12,"estoqueAtual":3}
        """.trimIndent()

    private val movimento = Movimento(42, 7, "Caneta", 12, 3, quantidadeSaida = 9)

    @Test
    fun `movimento válido é processado em cada resultado sem lançar`() {
        val alerta = AlertaEstoque(42, 7, "Caneta", 3, 10, NivelAlerta.ABAIXO_DO_MINIMO, Instant.EPOCH)
        every { alertaService.processar(movimento) } returnsMany
            listOf(
                ResultadoProcessamento.Criado(listOf(alerta)),
                ResultadoProcessamento.SemAlerta,
                ResultadoProcessamento.Duplicado,
            )

        repeat(3) { listener.consumir(evento) }

        verify(exactly = 3) { alertaService.processar(movimento) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["não é json", """{"eventType":"MOVIMENTO_ESTOQUE","produtoId":7}"""])
    fun `payload inválido lança para a mensagem voltar à fila e chegar à DLQ`(payload: String) {
        val erro = assertFailsWith<MovimentoInvalidoException> { listener.consumir(payload) }

        assertTrue(erro.message!!.contains(payload.take(20)))
        verify(exactly = 0) { alertaService.processar(any()) }
    }

    @Test
    fun `falha do banco também lança`() {
        every { alertaService.processar(movimento) } throws IllegalStateException("banco fora")

        assertFailsWith<IllegalStateException> { listener.consumir(evento) }
    }
}
