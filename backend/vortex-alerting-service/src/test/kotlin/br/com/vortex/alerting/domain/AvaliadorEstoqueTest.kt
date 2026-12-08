package br.com.vortex.alerting.domain

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

class AvaliadorEstoqueTest {
    @ParameterizedTest(name = "{0} -> {1} com mínimo {2}: {3}")
    @CsvSource(
        nullValues = ["-"],
        value = [
            // Crossing the minimum downwards
            "12, 8, 10, ABAIXO_DO_MINIMO",
            "10, 9, 10, ABAIXO_DO_MINIMO",
            "10, 1, 10, ABAIXO_DO_MINIMO",
            // Already below: no new alert on each sale
            "8, 6, 10, -",
            "9, 9, 10, -",
            // Still at or above the minimum
            "20, 10, 10, -",
            "20, 15, 10, -",
            // Running out is its own crossing, even for a product already low
            "8, 0, 10, ESGOTADO",
            "12, 0, 10, ESGOTADO",
            "3, -2, 10, ESGOTADO",
            // Already out of stock: no new alert
            "0, 0, 10, -",
            "0, -1, 10, -",
            // Restocking never alerts
            "0, 5, 10, -",
            "5, 50, 10, -",
            // Minimum zero: only running out alerts
            "5, 1, 0, -",
            "1, 0, 0, ESGOTADO",
        ],
    )
    fun `alerta só na travessia do limiar`(
        anterior: Int,
        atual: Int,
        minimo: Int,
        esperado: NivelAlerta?,
    ) {
        assertEquals(esperado, AvaliadorEstoque.avaliar(anterior, atual, minimo))
    }
}
