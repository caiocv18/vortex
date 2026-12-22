package br.com.vortex.alerting.notificacao

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.Notificacao
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.domain.Limit
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Without a webhook URL there is no sender and no scheduler. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
// Read from the environment, not pasted into the expression: a quote in the URL would break the SpEL
@ConditionalOnExpression("!environment.getProperty('alerting.webhook.url', '').isBlank()")
class NotificacaoConfig {
    @Bean
    fun notificadorTurnward(
        alertas: AlertaEstoqueRepository,
        properties: AlertingProperties,
        restClientBuilder: RestClient.Builder,
        clock: Clock,
    ) = NotificadorTurnward(alertas, properties, restClientBuilder, clock)
}

/**
 * Delivers the waiting alerts to Turnward's webhook, oldest first, at least once: the webhook answers a repeated
 * alert with the turn it already has, so sending again after a crash or a lost answer is safe.
 *
 * A 4xx other than 408 and 429 is final: the same body will not be accepted later, and retrying it would hold
 * the whole queue behind it. Anything else, a redirect included, ends the round and leaves the alert waiting,
 * because the next ones would most likely fail too. No transaction is open during the call.
 */
class NotificadorTurnward(
    private val alertas: AlertaEstoqueRepository,
    private val properties: AlertingProperties,
    restClientBuilder: RestClient.Builder,
    private val clock: Clock,
) {
    private val restClient =
        restClientBuilder
            .requestFactory(
                SimpleClientHttpRequestFactory().apply {
                    setConnectTimeout(TIMEOUT)
                    setReadTimeout(TIMEOUT)
                },
            ).build()

    /** Logs an outage once, not at every round. Only the scheduler's thread touches it. */
    private var foraDoAr = false

    @Scheduled(fixedDelayString = "\${alerting.webhook.intervalo:2s}")
    fun enviarPendentes() {
        val pendentes = alertas.findAllByNotificacaoOrderByIdAsc(Notificacao.PENDENTE, Limit.of(properties.webhook.lote))
        for (alerta in pendentes) {
            val resultado = enviar(alerta) ?: return
            alertas.marcarNotificacao(alerta.id!!, resultado, Instant.now(clock))
        }
    }

    /** How the delivery ended, or `null` when it has to be tried again. */
    private fun enviar(alerta: AlertaEstoque): Notificacao? {
        val resposta =
            try {
                restClient
                    .post()
                    .uri(properties.webhook.url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(alerta.paraPayload())
                    .retrieve()
                    .toBodilessEntity()
            } catch (e: HttpClientErrorException) {
                if (e.statusCode.value() in REPETIVEIS) return adiar(alerta, e.message)
                log.error("Webhook recusou o alerta {}, que não será reenviado: {}", alerta.id, e.message)
                return Notificacao.RECUSADA
            } catch (e: RestClientException) {
                return adiar(alerta, e.message)
            }
        // A redirect is not an error for retrieve(), and a POST is not followed: the alert did not arrive
        if (!resposta.statusCode.is2xxSuccessful) return adiar(alerta, "HTTP ${resposta.statusCode.value()}")
        foraDoAr = false
        log.info("Alerta {} entregue ao webhook", alerta.id)
        return Notificacao.ENVIADA
    }

    private fun adiar(
        alerta: AlertaEstoque,
        motivo: String?,
    ): Notificacao? {
        if (!foraDoAr) log.warn("Webhook indisponível, alertas seguem na fila a partir do {}: {}", alerta.id, motivo)
        foraDoAr = true
        return null
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(3)

        /** Request Timeout and Too Many Requests: the same body may be accepted later. */
        val REPETIVEIS = setOf(408, 429)
        val log = LoggerFactory.getLogger(NotificadorTurnward::class.java)
    }
}
