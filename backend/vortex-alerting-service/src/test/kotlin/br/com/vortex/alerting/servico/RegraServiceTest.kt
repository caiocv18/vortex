package br.com.vortex.alerting.servico

import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class RegraServiceTest {
    private val agora = Instant.parse("2026-12-08T10:00:00Z")
    private val regras = mockk<RegraEstoqueMinimoRepository>()
    private val service = RegraService(regras, Clock.fixed(agora, ZoneOffset.UTC))

    @Test
    fun `definir cria a regra quando o produto não tem`() {
        every { regras.findByProdutoId(7) } returns null
        every { regras.save(any()) } answers { firstArg() }

        val regra = service.definir(7, 15)

        assertEquals(7, regra.produtoId)
        assertEquals(15, regra.quantidadeMinima)
        assertEquals(agora, regra.atualizadaEm)
    }

    @Test
    fun `definir troca o mínimo da regra existente`() {
        val existente = RegraEstoqueMinimo(7, 5, agora.minusSeconds(3600), id = 1)
        every { regras.findByProdutoId(7) } returns existente
        every { regras.save(existente) } returns existente

        val regra = service.definir(7, 20)

        assertSame(existente, regra)
        assertEquals(20, regra.quantidadeMinima)
        assertEquals(agora, regra.atualizadaEm)
    }

    @Test
    fun `listar e buscar delegam ao repositório`() {
        val regra = RegraEstoqueMinimo(7, 5, agora)
        every { regras.findAllByOrderByProdutoIdAsc() } returns listOf(regra)
        every { regras.findByProdutoId(7) } returns regra

        assertEquals(listOf(regra), service.listar())
        assertSame(regra, service.buscar(7))
    }

    @Test
    fun `buscar regra inexistente falha`() {
        every { regras.findByProdutoId(9) } returns null

        val erro = assertFailsWith<RegraNaoEncontradaException> { service.buscar(9) }
        assertEquals("Regra do produto 9 não encontrada", erro.message)
    }

    @Test
    fun `remover apaga a regra do produto`() {
        val regra = RegraEstoqueMinimo(7, 5, agora)
        every { regras.findByProdutoId(7) } returns regra
        justRun { regras.delete(regra) }

        service.remover(7)

        verify { regras.delete(regra) }
    }
}
