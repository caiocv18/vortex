package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.KafkaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import io.awspring.cloud.sns.core.SnsNotification;
import io.awspring.cloud.sns.core.SnsOperations;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Publica os eventos de negócio num tópico SNS só ({@code sns.topico.eventos}), o broker da nuvem (ADR 0018).
 *
 * <p>Cada evento sai como o JSON que o Kafka também recebe, com o {@code eventType} repetido como atributo da
 * mensagem: é por ele que a filter policy de cada assinatura escolhe o que a fila dela recebe. A montagem dos
 * eventos está em {@link AbstractMessageBrokerService}; aqui fica só o envio.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "sns.enabled", havingValue = "true")
public class SnsProducerService extends AbstractMessageBrokerService {

    /** Nome do atributo de mensagem que as filter policies leem. */
    public static final String ATRIBUTO_TIPO = "eventType";

    private final SnsOperations snsOperations;

    @Value("${sns.topico.eventos}")
    private String topicoEventos;

    @Value("${sns.fallback.enabled:true}")
    private boolean fallbackEnabled;

    public SnsProducerService(SnsOperations snsOperations) {
        this.snsOperations = snsOperations;
    }

    @Override
    protected boolean isEnabled() {
        return true;
    }

    @Override
    protected boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    @Override
    protected void enviarMovimento(MovimentoEstoqueEventDTO event) {
        publicar(event, "movimento de estoque");
    }

    @Override
    protected void enviarProduto(ProdutoEventDTO event) {
        publicar(event, "produto " + event.getAction());
    }

    @Override
    protected void enviarAlerta(AlertaEstoqueEventDTO event) {
        publicar(event, "alerta de estoque " + event.getTipoAlerta());
    }

    @Override
    protected void enviarAuditoria(AuditoriaEventDTO event) {
        publicar(event, "auditoria " + event.getAcao());
    }

    private void publicar(KafkaEventDTO event, String descricao) {
        try {
            snsOperations.sendNotification(topicoEventos,
                    SnsNotification.builder(event).header(ATRIBUTO_TIPO, event.getEventType()).build());
            log.debug("Evento {} publicado no SNS", descricao);
        } catch (Exception e) {
            tratarFalhaDeEnvio(descricao, topicoEventos, e);
        }
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String getType() {
        return "SNS";
    }
}
