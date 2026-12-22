package br.com.vortex.alerting.config

import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals

class AlertingPropertiesTest {
    @Test
    fun `sem configuração o mínimo padrão é 10, o mesmo limiar baixo do app`() {
        assertEquals(10, AlertingProperties().quantidadeMinimaPadrao)
    }

    @Test
    fun `sem configuração a regra de saída compara 30 saídas, pede 10 e usa 3 desvios, e o envio fica desligado`() {
        val properties = AlertingProperties()
        assertEquals(AlertingProperties.Anomalia(30, 10, 3.0), properties.anomalia)
        assertEquals("", properties.webhook.url)
        assertEquals(Duration.ofHours(1), properties.webhook.cooldown)
        assertEquals(20, properties.webhook.lote)
    }
}
