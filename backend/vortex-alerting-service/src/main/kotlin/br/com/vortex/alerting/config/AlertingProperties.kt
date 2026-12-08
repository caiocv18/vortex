package br.com.vortex.alerting.config

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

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
)
