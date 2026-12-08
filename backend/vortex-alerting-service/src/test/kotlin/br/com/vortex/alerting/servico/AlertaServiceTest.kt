package br.com.vortex.alerting.servico

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.MovimentoProcessado
import br.com.vortex.alerting.domain.MovimentoProcessadoRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import br.com.vortex.alerting.domain.StatusAlerta
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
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

        val criado = assertIs<ResultadoProcessamento.Criado>(resultado)
        assertEquals(NivelAlerta.ABAIXO_DO_MINIMO, criado.alerta.nivel)
        assertEquals(30, criado.alerta.quantidadeMinima)
        assertEquals(25, criado.alerta.estoqueAtual)
        assertEquals("Caneta", criado.alerta.produtoDescricao)
        assertEquals(agora, criado.alerta.criadoEm)
        assertEquals(StatusAlerta.ABERTO, criado.alerta.status)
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
