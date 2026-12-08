package br.com.vortex.alerting.config

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class AlertingPropertiesTest {
    @Test
    fun `sem configuração o mínimo padrão é 10, o mesmo limiar baixo do app`() {
        assertEquals(10, AlertingProperties().quantidadeMinimaPadrao)
    }
}
