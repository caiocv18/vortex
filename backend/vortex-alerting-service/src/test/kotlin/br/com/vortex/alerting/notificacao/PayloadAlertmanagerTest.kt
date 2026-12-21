package br.com.vortex.alerting.notificacao

import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.NivelAlerta
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals

class PayloadAlertmanagerTest {
    private val criado = Instant.parse("2026-12-21T20:30:00.123456Z")

    private fun alerta(nivel: NivelAlerta) =
        AlertaEstoque(
            movimentoId = 42,
            produtoId = 7,
            produtoDescricao = null,
            estoqueAtual = 3,
            quantidadeMinima = 10,
            nivel = nivel,
            criadoEm = criado,
            quantidadeSaida = 9.takeIf { nivel == NivelAlerta.SAIDA_ANOMALA },
            limiteSaida = 8.takeIf { nivel == NivelAlerta.SAIDA_ANOMALA },
            id = 5,
        )

    @Test
    fun `cada nível vira um alertname, um agente e uma severidade`() {
        val rotulos =
            NivelAlerta.entries.associateWith {
                alerta(it)
                    .paraPayload()
                    .alerts
                    .single()
                    .labels
            }

        assertEquals(
            mapOf(
                "alertname" to "MovimentoAnomalo",
                "tenant" to "vortex",
                "agent" to "incidentes",
                "severity" to "warning",
                "produtoId" to "7",
            ),
            rotulos.getValue(NivelAlerta.SAIDA_ANOMALA),
        )
        assertEquals(listOf("EstoqueBaixo", "reposicao", "warning"), rotulos.getValue(NivelAlerta.ABAIXO_DO_MINIMO).escolhidos())
        assertEquals(listOf("EstoqueEsgotado", "reposicao", "critical"), rotulos.getValue(NivelAlerta.ESGOTADO).escolhidos())
    }

    @Test
    fun `números vão nas anotações, sem os ausentes, e o início é o instante gravado`() {
        val payload = alerta(NivelAlerta.SAIDA_ANOMALA).paraPayload()

        assertEquals("4", payload.version)
        assertEquals("firing", payload.status)
        val alerta = payload.alerts.single()
        assertEquals("firing", alerta.status)
        assertEquals("2026-12-21T20:30:00.123456Z", alerta.startsAt)
        assertEquals(
            mapOf(
                "alertaId" to "5",
                "movimentoId" to "42",
                "estoqueAtual" to "3",
                "quantidadeMinima" to "10",
                "quantidadeSaida" to "9",
                "limiteSaida" to "8",
            ),
            alerta.annotations,
        )
    }

    private fun Map<String, String>.escolhidos() = listOf(getValue("alertname"), getValue("agent"), getValue("severity"))
}
