package br.com.vortex.alerting.servico

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.MovimentoProcessado
import br.com.vortex.alerting.domain.MovimentoProcessadoRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.Notificacao
import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import br.com.vortex.alerting.domain.StatusAlerta
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Limit
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class AlertaServiceTest {
    private val agora = Instant.parse("2026-12-08T10:00:00Z")
    private val alertas = mockk<AlertaEstoqueRepository>()
    private val regras = mockk<RegraEstoqueMinimoRepository>()
    private val processados = mockk<MovimentoProcessadoRepository>()
    private val service =
        AlertaService(alertas, regras, processados, AlertingProperties(quantidadeMinimaPadrao = 10), Clock.fixed(agora, ZoneOffset.UTC))
    private val comWebhook =
        AlertaService(
            alertas,
            regras,
            processados,
            AlertingProperties(webhook = AlertingProperties.Webhook(url = "http://turnward/webhooks/alertmanager")),
            Clock.fixed(agora, ZoneOffset.UTC),
        )

    /** Ten withdrawals of 4 or 6 units: mean 5, deviation 1, so the usual limit is 8. */
    private val historico = List(10) { if (it % 2 == 0) 4 else 6 }

    private fun saida(
        quantidade: Int,
        anterior: Int = 100,
    ) = Movimento(42, 7, "Caneta", anterior, anterior - quantidade, quantidade)

    private fun semRegraNemCooldown(recente: Boolean = false) {
        every { processados.existsById(42) } returns false
        every { processados.save(any()) } answers { firstArg() }
        every { processados.ultimasSaidas(7, Limit.of(30)) } returns historico
        every { regras.findByProdutoId(7) } returns null
        every { alertas.save(any()) } answers { firstArg() }
        every { alertas.existsByProdutoIdAndNivelAndNotificacaoInAndCriadoEmAfter(7, any(), any(), any()) } returns recente
    }

    @Test
    fun `saída acima do limite vira alerta pendente, com a quantidade e o limite, e o histórico ganha a saída`() {
        semRegraNemCooldown()

        val criado = assertIs<ResultadoProcessamento.Criado>(comWebhook.processar(saida(9)))

        val alerta = criado.alertas.single()
        assertEquals(NivelAlerta.SAIDA_ANOMALA, alerta.nivel)
        assertEquals(9, alerta.quantidadeSaida)
        assertEquals(8, alerta.limiteSaida)
        assertEquals(Notificacao.PENDENTE, alerta.notificacao)
        val gravado = slot<MovimentoProcessado>()
        verify { processados.save(capture(gravado)) }
        assertEquals(7, gravado.captured.produtoId)
        assertEquals(9, gravado.captured.quantidadeSaida)
        verify {
            alertas.existsByProdutoIdAndNivelAndNotificacaoInAndCriadoEmAfter(
                7,
                NivelAlerta.SAIDA_ANOMALA,
                listOf(Notificacao.PENDENTE, Notificacao.ENVIADA),
                agora.minusSeconds(3600),
            )
        }
    }

    @Test
    fun `saída no limite não alerta`() {
        semRegraNemCooldown()

        assertSame(ResultadoProcessamento.SemAlerta, comWebhook.processar(saida(8)))
    }

    @Test
    fun `sem histórico suficiente a saída grande não alerta`() {
        semRegraNemCooldown()
        every { processados.ultimasSaidas(7, Limit.of(30)) } returns historico.take(9)

        assertSame(ResultadoProcessamento.SemAlerta, comWebhook.processar(saida(500, anterior = 1000)))
    }

    @Test
    fun `saída que é anômala e esgota o produto gera os dois alertas`() {
        semRegraNemCooldown()

        val criado = assertIs<ResultadoProcessamento.Criado>(comWebhook.processar(saida(20, anterior = 20)))

        assertEquals(listOf(NivelAlerta.ESGOTADO, NivelAlerta.SAIDA_ANOMALA), criado.alertas.map { it.nivel })
        assertEquals(listOf(null, 20), criado.alertas.map { it.quantidadeSaida })
    }

    @Test
    fun `mesmo produto e nível notificados há menos de uma hora ficam suprimidos, mas o alerta é gravado`() {
        semRegraNemCooldown(recente = true)

        val criado = assertIs<ResultadoProcessamento.Criado>(comWebhook.processar(saida(9)))

        assertEquals(Notificacao.SUPRIMIDA, criado.alertas.single().notificacao)
        verify { alertas.save(any()) }
    }

    @Test
    fun `sem url do webhook o alerta nasce desligado, sem consultar o cooldown`() {
        semRegraNemCooldown(recente = true)

        val criado = assertIs<ResultadoProcessamento.Criado>(service.processar(saida(9)))

        assertEquals(Notificacao.DESLIGADA, criado.alertas.single().notificacao)
        verify(exactly = 0) { alertas.existsByProdutoIdAndNivelAndNotificacaoInAndCriadoEmAfter(any(), any(), any(), any()) }
    }

    private fun movimento(
        anterior: Int,
        atual: Int,
    ) = Movimento(movimentoId = 42, produtoId = 7, produtoDescricao = "Caneta", estoqueAnterior = anterior, estoqueAtual = atual)

    @Test
    fun `movimento já processado não gera nada`() {
        every { processados.existsById(42) } returns true

        assertSame(ResultadoProcessamento.Duplicado, service.processar(movimento(12, 3)))

        verify(exactly = 0) { processados.save(any()) }
        verify(exactly = 0) { alertas.save(any()) }
    }

    @Test
    fun `sem regra usa o mínimo padrão e grava o processado mesmo sem alerta`() {
        every { processados.existsById(42) } returns false
        every { processados.save(any()) } answers { firstArg() }
        every { regras.findByProdutoId(7) } returns null

        assertSame(ResultadoProcessamento.SemAlerta, service.processar(movimento(20, 15)))

        val gravado = slot<MovimentoProcessado>()
        verify { processados.save(capture(gravado)) }
        assertEquals(42, gravado.captured.movimentoId)
        assertEquals(agora, gravado.captured.processadoEm)
        verify(exactly = 0) { alertas.save(any()) }
    }

    @Test
    fun `regra do produto vence o padrão e o alerta guarda o mínimo usado`() {
        every { processados.existsById(42) } returns false
        every { processados.save(any()) } answers { firstArg() }
        every { regras.findByProdutoId(7) } returns RegraEstoqueMinimo(7, 30, agora)
        every { alertas.save(any()) } answers { firstArg() }

        val resultado = service.processar(movimento(31, 25))

        val criado = assertIs<ResultadoProcessamento.Criado>(resultado).alertas.single()
        assertEquals(NivelAlerta.ABAIXO_DO_MINIMO, criado.nivel)
        assertEquals(30, criado.quantidadeMinima)
        assertEquals(25, criado.estoqueAtual)
        assertEquals("Caneta", criado.produtoDescricao)
        assertEquals(agora, criado.criadoEm)
        assertEquals(StatusAlerta.ABERTO, criado.status)
    }

    @Test
    fun `listar sem status traz todos e com status filtra`() {
        val todos = listOf(alerta())
        val abertos = listOf(alerta())
        every { alertas.findAllByOrderByCriadoEmDescIdDesc() } returns todos
        every { alertas.findAllByStatusOrderByCriadoEmDescIdDesc(StatusAlerta.ABERTO) } returns abertos

        assertSame(todos, service.listar(null))
        assertSame(abertos, service.listar(StatusAlerta.ABERTO))
    }

    @Test
    fun `reconhecer devolve o alerta reconhecido`() {
        val alerta = alerta()
        every { alertas.findById(5) } returns Optional.of(alerta)

        val reconhecido = service.reconhecer(5)

        assertEquals(StatusAlerta.RECONHECIDO, reconhecido.status)
        assertEquals(agora, reconhecido.reconhecidoEm)
    }

    @Test
    fun `reconhecer alerta inexistente falha`() {
        every { alertas.findById(5) } returns Optional.empty()

        val erro = assertFailsWith<AlertaNaoEncontradoException> { service.reconhecer(5) }
        assertEquals("Alerta 5 não encontrado", erro.message)
    }

    private fun alerta() =
        AlertaEstoque(
            movimentoId = 1,
            produtoId = 7,
            produtoDescricao = null,
            estoqueAtual = 0,
            quantidadeMinima = 10,
            nivel = NivelAlerta.ESGOTADO,
            criadoEm = agora,
            id = 5,
        )
}
