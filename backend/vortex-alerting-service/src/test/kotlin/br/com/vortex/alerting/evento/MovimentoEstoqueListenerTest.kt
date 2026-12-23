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
import org.springframework.kafka.support.Acknowledgment
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MovimentoEstoqueListenerTest {
    private val alertaService = mockk<AlertaService>()
    private val ack = mockk<Acknowledgment>(relaxed = true)
    private val listener = MovimentoEstoqueListener(alertaService, JsonMapper.builder().addModule(kotlinModule()).build())

    /** The shape the app's MovimentoEstoqueEventDTO serializes to, with the fields this service ignores. */
    private val eventoDoApp =
        """
        {"eventId":"9b0f","timestamp":"2026-12-08T07:00:00","eventType":"MOVIMENTO_ESTOQUE","version":"1.0",
         "sessionId":null,"userId":null,"metadata":null,"movimentoId":42,"produtoId":7,
         "produtoDescricao":"Caneta","tipoMovimentacao":"SAIDA","quantidadeMovimentada":9,"valorVenda":30.00,
         "valorFornecedor":12.50,"estoqueAnterior":12,"estoqueAtual":3,"dataMovimento":"2026-12-08T07:00:00",
         "lucro":157.50,"tipoProduto":"Papelaria"}
        """.trimIndent()

    private val movimento = Movimento(42, 7, "Caneta", 12, 3, quantidadeSaida = 9)

    @Test
    fun `evento do app vira movimento e cria alerta`() {
        val alerta = AlertaEstoque(42, 7, "Caneta", 3, 10, NivelAlerta.ABAIXO_DO_MINIMO, Instant.EPOCH)
        every { alertaService.processar(movimento) } returns ResultadoProcessamento.Criado(listOf(alerta))

        listener.consumir(eventoDoApp, ack)

        verify { alertaService.processar(movimento) }
        verify { ack.acknowledge() }
    }

    @Test
    fun `movimento sem alerta e duplicado também confirmam o offset`() {
        every { alertaService.processar(movimento) } returnsMany
            listOf(ResultadoProcessamento.SemAlerta, ResultadoProcessamento.Duplicado)

        listener.consumir(eventoDoApp, ack)
        listener.consumir(eventoDoApp, ack)

        verify(exactly = 2) { ack.acknowledge() }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "não é json",
            """{"movimentoId":"abc"}""",
            """{"eventType":"MOVIMENTO_ESTOQUE","produtoId":7,"estoqueAnterior":12,"estoqueAtual":3}""",
        ],
    )
    fun `payload inválido é descartado sem chamar o serviço`(payload: String) {
        listener.consumir(payload, ack)

        verify(exactly = 0) { alertaService.processar(any()) }
        verify { ack.acknowledge() }
    }

    @Test
    fun `falha do serviço não confirma o offset`() {
        every { alertaService.processar(movimento) } throws IllegalStateException("banco fora")

        runCatching { listener.consumir(eventoDoApp, ack) }

        verify(exactly = 0) { ack.acknowledge() }
    }
}

class ParaMovimentoTest {
    private val completo = MovimentoEstoqueEvento("MOVIMENTO_ESTOQUE", 42, 7, "Caneta", 12, 3)

    @Test
    fun `evento completo vira movimento`() {
        assertEquals(Movimento(42, 7, "Caneta", 12, 3), completo.paraMovimento())
    }

    @Test
    fun `só a saída leva a quantidade para a regra de saída anômala`() {
        val saida = completo.copy(tipoMovimentacao = "SAIDA", quantidadeMovimentada = 9)
        assertEquals(9, saida.paraMovimento()?.quantidadeSaida)
        assertNull(saida.copy(tipoMovimentacao = "ENTRADA").paraMovimento()?.quantidadeSaida)
        assertNull(saida.copy(quantidadeMovimentada = null).paraMovimento()?.quantidadeSaida)
    }

    @Test
    fun `evento sem eventType é aceito como movimento`() {
        assertEquals(Movimento(42, 7, null, 12, 3), completo.copy(eventType = null, produtoDescricao = null).paraMovimento())
    }

    @Test
    fun `evento de outro tipo é recusado`() {
        assertNull(completo.copy(eventType = "PRODUTO_EVENT").paraMovimento())
    }

    @Test
    fun `cada campo obrigatório ausente recusa o evento`() {
        assertNull(completo.copy(movimentoId = null).paraMovimento())
        assertNull(completo.copy(produtoId = null).paraMovimento())
        assertNull(completo.copy(estoqueAnterior = null).paraMovimento())
        assertNull(completo.copy(estoqueAtual = null).paraMovimento())
    }
}
