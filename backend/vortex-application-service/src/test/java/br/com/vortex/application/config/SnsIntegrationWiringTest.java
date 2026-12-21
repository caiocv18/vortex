package br.com.vortex.application.config;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.service.MessageBrokerService;
import br.com.vortex.application.service.MovimentoEstoqueService;
import io.awspring.cloud.sns.core.SnsNotification;
import io.awspring.cloud.sns.core.SnsOperations;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * Com {@code message.broker.type=sns} o factory entrega o broker SNS, e um movimento síncrono sai no tópico com
 * o eventType que a assinatura da fila de alertas filtra. Sem AWS: o envio vai para um mock.
 */
@SpringBootTest(properties = {
        "sns.enabled=true",
        "message.broker.type=sns",
        "sns.topico.eventos=arn:aws:sns:us-east-1:000000000000:vortex-events",
        "spring.cloud.aws.credentials.access-key=test-access-key",
        "spring.cloud.aws.credentials.secret-key=test-secret-key"})
@ActiveProfiles("test")
class SnsIntegrationWiringTest {

    @Autowired
    private MessageBrokerService messageBrokerService;

    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;

    @MockitoBean
    private SnsOperations snsOperations;

    @Test
    void movimentoSaiNoTopicoComOAtributoDaFilterPolicy() {
        assertEquals("SNS", messageBrokerService.getType());
        MovimentoEstoqueDTO movimento = new MovimentoEstoqueDTO();
        movimento.setProdutoId(1L);
        movimento.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        movimento.setQuantidadeMovimentada(3);

        movimentoEstoqueService.criar(movimento, "user-1");

        ArgumentCaptor<SnsNotification<?>> enviadas = ArgumentCaptor.captor();
        verify(snsOperations, atLeastOnce())
                .sendNotification(eq("arn:aws:sns:us-east-1:000000000000:vortex-events"), enviadas.capture());
        Map<Object, Object> porTipo = enviadas.getAllValues().stream()
                .collect(Collectors.toMap(n -> n.getHeaders().get("eventType"), SnsNotification::getPayload, (a, b) -> a));
        assertEquals(1L, ((MovimentoEstoqueEventDTO) porTipo.get("MOVIMENTO_ESTOQUE")).getProdutoId());
        assertTrue(porTipo.containsKey("AUDITORIA"));
    }
}
