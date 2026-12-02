package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;

/**
 * Serviço responsável por publicar eventos no Apache Kafka.
 *
 * Este serviço permite:
 * - Event Sourcing para todas as operações do sistema
 * - Integração assíncrona com sistemas externos
 * - Auditoria completa de operações
 * - Alertas em tempo real
 * - Fallback quando Kafka não está disponível
 *
 * A montagem dos eventos está em {@link AbstractMessageBrokerService}; aqui ficam só os tópicos e as chaves.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "kafka.enabled", havingValue = "true")
public class KafkaProducerService extends AbstractMessageBrokerService {

    private static final String CHAVE_PRODUTO = "produto-";

    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${kafka.topics.movimento-estoque:vortex.movimento.estoque}")
    private String movimentoEstoqueTopic;

    @Value("${kafka.topics.produto-events:vortex.produto.events}")
    private String produtoEventsTopic;

    @Value("${kafka.topics.alertas-estoque:vortex.alertas.estoque}")
    private String alertasEstoqueTopic;

    @Value("${kafka.topics.auditoria:vortex.auditoria}")
    private String auditoriaTopic;

    @Value("${kafka.enabled:true}")
    private boolean kafkaEnabled;

    @Value("${kafka.fallback.enabled:true}")
    private boolean fallbackEnabled;

    public KafkaProducerService(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    protected boolean isEnabled() {
        return kafkaEnabled;
    }

    @Override
    protected boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    @Override
    protected void enviarMovimento(MovimentoEstoqueEventDTO event) {
        publishEventWithFallback(movimentoEstoqueTopic, CHAVE_PRODUTO + event.getProdutoId(), event,
                "movimento de estoque");
    }

    @Override
    protected void enviarProduto(ProdutoEventDTO event) {
        publishEventWithFallback(produtoEventsTopic, CHAVE_PRODUTO + event.getProdutoId(), event,
                "produto " + event.getAction());
    }

    @Override
    protected void enviarAlerta(AlertaEstoqueEventDTO event) {
        publishEventWithFallback(alertasEstoqueTopic, "alerta-" + CHAVE_PRODUTO + event.getProdutoId(), event,
                "alerta de estoque " + event.getTipoAlerta());
    }

    @Override
    protected void enviarAuditoria(AuditoriaEventDTO event) {
        publishEventWithFallback(auditoriaTopic, "auditoria-" + event.getEntidade() + "-" + event.getEntidadeId(),
                event, "auditoria " + event.getAcao());
    }

    private void publishEventWithFallback(String topic, String key, Object event, String eventType) {
        try {
            CompletableFuture<SendResult<String, Object>> future = kafkaTemplate.send(topic, key, event);

            future.whenComplete((result, ex) -> {
                if (ex == null) {
                    log.debug("Evento {} publicado com sucesso - Topic: {}, Key: {}", eventType, topic, key);
                } else {
                    log.error("Erro ao publicar evento {} - Topic: {}, Key: {}", eventType, topic, key, ex);
                    if (fallbackEnabled) {
                        log.info("Fallback ativado para evento {} - operação continuará", eventType);
                    }
                }
            });
        } catch (Exception e) {
            tratarFalhaDeEnvio(eventType, topic, e);
        }
    }

    /**
     * Verifica se o Kafka está disponível.
     */
    public boolean isKafkaAvailable() {
        if (!kafkaEnabled) {
            return false;
        }

        try {
            // Tenta enviar um evento de teste
            kafkaTemplate.send("test-topic", "test-key", "test-message");
            return true;
        } catch (Exception e) {
            log.warn("Kafka não está disponível: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public boolean isAvailable() {
        return isKafkaAvailable();
    }

    @Override
    public String getType() {
        return "Kafka";
    }
}
