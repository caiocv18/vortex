package br.com.vortex.alerting.config

import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/**
 * Settings under `alerting.*`.
 *
 * @property quantidadeMinimaPadrao minimum stock used for a product that has no rule of its own
 */
@Validated
@ConfigurationProperties(prefix = "alerting")
data class AlertingProperties(
    @field:Min(0)
    val quantidadeMinimaPadrao: Int = 10,
    @field:Valid
    val anomalia: Anomalia = Anomalia(),
    @field:Valid
    val webhook: Webhook = Webhook(),
) {
    /**
     * @property janela how many of the product's latest withdrawals are compared
     * @property minimoHistorico withdrawals needed before the rule says anything
     * @property fator standard deviations above the mean
     */
    data class Anomalia(
        @field:Min(1)
        val janela: Int = 30,
        @field:Min(1)
        val minimoHistorico: Int = 10,
        @field:Positive
        val fator: Double = 3.0,
    )

    /**
     * @property url endpoint that takes an Alertmanager payload (version 4); empty turns the delivery off
     * @property cooldown time during which the same product and level is not notified again
     * @property lote alerts sent per round
     */
    data class Webhook(
        val url: String = "",
        val cooldown: Duration = Duration.ofHours(1),
        @field:Min(1)
        val lote: Int = 20,
    )
}
