package br.com.vortex.alerting.notificacao

import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.NivelAlerta

/** The part of Alertmanager's webhook payload, version 4, that Turnward reads. */
data class PayloadAlertmanager(
    val alerts: List<Alerta>,
    val version: String = "4",
    val status: String = FIRING,
) {
    data class Alerta(
        val labels: Map<String, String>,
        val annotations: Map<String, String>,
        val startsAt: String,
        val status: String = FIRING,
    )

    private companion object {
        const val FIRING = "firing"
    }
}

/**
 * Turnward derives the turn from the labels and from startsAt, so both must be the same on every delivery of one
 * alert: the numbers of the movement go into the annotations, and the alert must come from the database, which
 * keeps fewer digits of the instant than the memory does.
 */
fun AlertaEstoque.paraPayload(): PayloadAlertmanager {
    val (nome, agente, severidade) =
        when (nivel) {
            NivelAlerta.ABAIXO_DO_MINIMO -> Triple("EstoqueBaixo", "reposicao", "warning")
            NivelAlerta.ESGOTADO -> Triple("EstoqueEsgotado", "reposicao", "critical")
            NivelAlerta.SAIDA_ANOMALA -> Triple("MovimentoAnomalo", "incidentes", "warning")
        }
    val anotacoes =
        mapOf(
            "alertaId" to id,
            "movimentoId" to movimentoId,
            "produtoDescricao" to produtoDescricao,
            "estoqueAtual" to estoqueAtual,
            "quantidadeMinima" to quantidadeMinima,
            "quantidadeSaida" to quantidadeSaida,
            "limiteSaida" to limiteSaida,
        )
    return PayloadAlertmanager(
        listOf(
            PayloadAlertmanager.Alerta(
                labels =
                    mapOf(
                        "alertname" to nome,
                        "tenant" to "vortex",
                        "agent" to agente,
                        "severity" to severidade,
                        "produtoId" to produtoId.toString(),
                    ),
                annotations = anotacoes.filterValues { it != null }.mapValues { it.value.toString() },
                startsAt = criadoEm.toString(),
            ),
        ),
    )
}
