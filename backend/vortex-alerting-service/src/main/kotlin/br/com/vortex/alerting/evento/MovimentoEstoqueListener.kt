package br.com.vortex.alerting.evento

import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.Movimento
import br.com.vortex.alerting.servico.ResultadoProcessamento
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.support.Acknowledgment
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

/**
 * Consumes vortex.movimento.estoque with its own consumer group, so the app's consumers keep their offsets.
 *
 * The value arrives as a String and is read here: the app's JacksonJsonSerializer writes a __TypeId__ header
 * with its own Java class, which does not exist in this service. A payload that cannot become a movement is a
 * poison pill: it is logged and acknowledged, never retried. A database failure is not acknowledged, so the
 * container's error handler retries it, and the idempotency of [AlertaService.processar] makes the retry safe.
 */
@Component
@ConditionalOnProperty(name = ["alerting.kafka.enabled"], havingValue = "true")
class MovimentoEstoqueListener(
    private val alertaService: AlertaService,
    private val jsonMapper: JsonMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(topics = ["\${alerting.kafka.topico}"], groupId = "\${alerting.kafka.group-id}")
    fun consumir(
        payload: String,
        ack: Acknowledgment,
    ) {
        val movimento = jsonMapper.lerMovimento(payload)
        if (movimento == null) {
            log.warn("Evento de movimento descartado, payload inválido: {}", payload.take(LIMITE_LOG))
        } else {
            registrar(log, movimento, alertaService.processar(movimento))
        }
        ack.acknowledge()
    }

    private companion object {
        const val LIMITE_LOG = 200
    }
}

/** The movement in [payload], or `null` when it is not JSON or not a usable movement. */
internal fun JsonMapper.lerMovimento(payload: String): Movimento? {
    val evento =
        try {
            readValue(payload, MovimentoEstoqueEvento::class.java)
        } catch (e: JacksonException) {
            LoggerFactory.getLogger(MovimentoEstoqueListener::class.java).debug("JSON inválido", e)
            return null
        }
    return evento.paraMovimento()
}

/** The same log lines for both transports. */
internal fun registrar(
    log: Logger,
    movimento: Movimento,
    resultado: ResultadoProcessamento,
) {
    when (resultado) {
        is ResultadoProcessamento.Criado -> {
            resultado.alertas.forEach {
                log.info(
                    "Alerta {} do produto {}: estoque {}, mínimo {}, saída {}, notificação {}",
                    it.nivel,
                    it.produtoId,
                    it.estoqueAtual,
                    it.quantidadeMinima,
                    movimento.quantidadeSaida,
                    it.notificacao,
                )
            }
        }

        ResultadoProcessamento.SemAlerta -> {
            log.debug("Movimento {} sem alerta", movimento.movimentoId)
        }

        ResultadoProcessamento.Duplicado -> {
            log.info("Movimento {} já processado", movimento.movimentoId)
        }
    }
}

/** Null when a field the rule needs is missing, or when the event is not a stock movement. */
internal fun MovimentoEstoqueEvento.paraMovimento(): Movimento? {
    if (eventType != null && eventType != TIPO_MOVIMENTO) return null
    return Movimento(
        movimentoId = movimentoId ?: return null,
        produtoId = produtoId ?: return null,
        produtoDescricao = produtoDescricao,
        estoqueAnterior = estoqueAnterior ?: return null,
        estoqueAtual = estoqueAtual ?: return null,
        // Optional: without it the stock rule still applies and only the withdrawal rule is skipped
        quantidadeSaida = quantidadeMovimentada.takeIf { tipoMovimentacao == TIPO_SAIDA },
    )
}

private const val TIPO_MOVIMENTO = "MOVIMENTO_ESTOQUE"
private const val TIPO_SAIDA = "SAIDA"
