package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * Serviço responsável por publicar eventos no RabbitMQ.
 *
 * Este serviço permite:
 * - Event Sourcing para todas as operações do sistema
 * - Integração assíncrona com sistemas externos
 * - Auditoria completa de operações
 * - Alertas em tempo real
 * - Fallback quando RabbitMQ não está disponível
 *
 * A montagem dos eventos está em {@link AbstractMessageBrokerService}; aqui ficam só as routing keys.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "rabbitmq.enabled", havingValue = "true")
public class RabbitMQProducerService extends AbstractMessageBrokerService {

    private final RabbitTemplate rabbitTemplate;

    @Value("${rabbitmq.exchange.name:vortex.exchange}")
    private String exchangeName;

    @Value("${rabbitmq.enabled:true}")
    private boolean rabbitMQEnabled;

    @Value("${rabbitmq.fallback.enabled:true}")
    private boolean fallbackEnabled;

    public RabbitMQProducerService(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    protected boolean isEnabled() {
        return rabbitMQEnabled;
    }

    @Override
    protected boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    @Override
    protected void enviarMovimento(MovimentoEstoqueEventDTO event) {
        publishEventWithFallback("vortex.movimento.estoque.created", event, "movimento de estoque");
    }

    @Override
    protected void enviarProduto(ProdutoEventDTO event) {
        publishEventWithFallback("vortex.produto.events." + minusculas(event.getAction()), event,
                "produto " + event.getAction());
    }

    @Override
    protected void enviarAlerta(AlertaEstoqueEventDTO event) {
        publishEventWithFallback("vortex.alertas.estoque." + minusculas(event.getTipoAlerta()), event,
                "alerta de estoque " + event.getTipoAlerta());
    }

    @Override
    protected void enviarAuditoria(AuditoriaEventDTO event) {
        publishEventWithFallback("vortex.auditoria." + minusculas(event.getAcao()), event,
                "auditoria " + event.getAcao());
    }

    @Override
    public boolean isAvailable() {
        if (!rabbitMQEnabled) {
            return false;
        }

        try {
            // Tenta enviar uma mensagem de teste
            rabbitTemplate.convertAndSend(exchangeName, "test.routing.key", "test-message");
            return true;
        } catch (Exception e) {
            log.warn("RabbitMQ não está disponível: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public String getType() {
        return "RabbitMQ";
    }

    private static String minusculas(String valor) {
        return valor.toLowerCase(Locale.ROOT);
    }

    private void publishEventWithFallback(String routingKey, Object event, String eventType) {
        try {
            rabbitTemplate.convertAndSend(exchangeName, routingKey, event);
            log.debug("Evento {} publicado com sucesso via RabbitMQ - RoutingKey: {}", eventType, routingKey);
        } catch (Exception e) {
            tratarFalhaDeEnvio(eventType, routingKey, e);
        }
    }
}
