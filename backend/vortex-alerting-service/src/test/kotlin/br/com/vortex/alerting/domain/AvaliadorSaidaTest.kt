package br.com.vortex.alerting.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AvaliadorSaidaTest {
    @Test
    fun `histórico menor que o mínimo não tem limite`() {
        assertNull(AvaliadorSaida.limite(List(9) { 5 }, minimoHistorico = 10, fator = 3.0))
    }

    @Test
    fun `desvio zero conta como uma unidade`() {
        // mean 5, deviation 0 raised to 1: 5 + 3 * 1
        assertEquals(8, AvaliadorSaida.limite(List(10) { 5 }, minimoHistorico = 10, fator = 3.0))
    }

    @Test
    fun `série sintética com uma saída fora da curva`() {
        // 30 days of 8 to 12 units: mean 10, population deviation sqrt(2), limit 10 + 3 * 1.414 = 14.24
        val serie = List(30) { 8 + it % 5 }
        val limite = AvaliadorSaida.limite(serie, minimoHistorico = 10, fator = 3.0)

        assertEquals(14, limite)
        assertEquals(listOf(40), (serie.take(29) + 40).filter { it > limite!! })
    }

    @Test
    fun `o fator escala o desvio`() {
        val serie = List(10) { if (it % 2 == 0) 0 else 20 }
        // mean 10, deviation 10
        assertEquals(20, AvaliadorSaida.limite(serie, minimoHistorico = 1, fator = 1.0))
        assertEquals(40, AvaliadorSaida.limite(serie, minimoHistorico = 1, fator = 3.0))
    }
}
