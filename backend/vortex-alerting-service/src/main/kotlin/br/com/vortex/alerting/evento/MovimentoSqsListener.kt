package br.com.vortex.alerting.evento

import br.com.vortex.alerting.servico.AlertaService
import io.awspring.cloud.sqs.annotation.SqsListener
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper

/** A message of the queue that is not a usable movement. Thrown so the message is not deleted. */
class MovimentoInvalidoException(
    payload: String,
) : RuntimeException("Mensagem que não é um movimento: ${payload.take(200)}")

/**
 * Reads the movements of the cloud from `alerting.sqs.fila`, an SQS queue subscribed to the app's SNS topic with
 * raw delivery and a filter on `eventType` (ADR 0018), so the body is the same JSON the Kafka listener reads.
 *
 * Unlike Kafka, nothing is dropped here: the container deletes a message only when this method returns, so an
 * invalid payload or a database failure goes back to the queue and, on the third receive, to its dead letter
 * queue. One message at a time, because the cooldown and the history of [AlertaService] assume one thread per
 * product (ADR 0017), and the container's default is ten (a poll may not bring more than that).
 */
@Component
@ConditionalOnProperty(name = ["alerting.sqs.enabled"], havingValue = "true")
class MovimentoSqsListener(
    private val alertaService: AlertaService,
    private val jsonMapper: JsonMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @SqsListener(value = ["\${alerting.sqs.fila}"], maxConcurrentMessages = "1", maxMessagesPerPoll = "1")
    fun consumir(payload: String) {
        val movimento = jsonMapper.lerMovimento(payload) ?: throw MovimentoInvalidoException(payload)
        registrar(log, movimento, alertaService.processar(movimento))
    }
}
