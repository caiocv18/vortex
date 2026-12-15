package br.com.vortex.application.dto;

/**
 * A mensageria com que a aplicação subiu. Não mede conexão nem conta mensagens.
 *
 * @param brokerEmUso quem publica os eventos de estoque; {@code NoOp} quando ninguém publica
 * @param rabbitmqEnabled {@code rabbitmq.enabled}
 * @param kafkaEnabled {@code kafka.enabled}
 * @param sqsEnabled {@code sqs.enabled}; o SQS corre à parte do broker de eventos
 */
public record ConfiguracaoMensageriaDTO(String brokerEmUso, boolean rabbitmqEnabled, boolean kafkaEnabled,
                                        boolean sqsEnabled) {
}
