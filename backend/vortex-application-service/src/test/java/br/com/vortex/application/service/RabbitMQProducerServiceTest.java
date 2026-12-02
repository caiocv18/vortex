package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static br.com.vortex.application.service.KafkaProducerServiceTest.movimento;
import static br.com.vortex.application.service.KafkaProducerServiceTest.produto;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Cada evento vai à exchange com a routing key do seu tipo; uma falha do RabbitMQ nunca derruba a operação. */
class RabbitMQProducerServiceTest {

    private static final String EXCHANGE = "vortex.exchange";

    private RabbitTemplate rabbitTemplate;
    private RabbitMQProducerService service;

    @BeforeEach
    void setUp() {
        rabbitTemplate = mock(RabbitTemplate.class);
        service = new RabbitMQProducerService(rabbitTemplate);
        ReflectionTestUtils.setField(service, "exchangeName", EXCHANGE);
        ReflectionTestUtils.setField(service, "rabbitMQEnabled", true);
        ReflectionTestUtils.setField(service, "fallbackEnabled", true);
    }

    @Test
    void eachEventGoesUnderTheRoutingKeyOfItsKind() {
        service.publicarMovimentoEstoque(movimento(TipoMovimentacao.ENTRADA, null), produto(), 40, "alice");
        service.publicarProdutoAtualizado(produto(), null, "alice");
        service.publicarAlertaEstoqueEsgotado(produto(), "alice");
        service.publicarAuditoria("UPDATE", "Produto", 7L, null, "alice", "SUCCESS", null);

        verify(rabbitTemplate).convertAndSend(eq(EXCHANGE), eq("vortex.movimento.estoque.created"),
                isA(MovimentoEstoqueEventDTO.class));
        verify(rabbitTemplate).convertAndSend(eq(EXCHANGE), eq("vortex.produto.events.updated"),
                isA(ProdutoEventDTO.class));
        verify(rabbitTemplate).convertAndSend(eq(EXCHANGE), eq("vortex.alertas.estoque.estoque_esgotado"),
                isA(AlertaEstoqueEventDTO.class));
        verify(rabbitTemplate).convertAndSend(eq(EXCHANGE), eq("vortex.auditoria.update"),
                isA(AuditoriaEventDTO.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedSendNeverFailsTheOperation(boolean fallback) {
        ReflectionTestUtils.setField(service, "fallbackEnabled", fallback);
        doThrow(new AmqpException("canal fechado"))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        assertDoesNotThrow(() -> service.publicarProdutoExcluido(produto(), "alice"));
    }

    @Test
    void disabledRabbitPublishesNothing() {
        ReflectionTestUtils.setField(service, "rabbitMQEnabled", false);

        service.publicarMovimentoEstoque(movimento(TipoMovimentacao.ENTRADA, null), produto(), 40, "alice");
        service.publicarAlertaEstoqueCritico(produto(), 5, "alice");

        verifyNoInteractions(rabbitTemplate);
        assertFalse(service.isAvailable());
    }

    @Test
    void availabilityFollowsATestMessage() {
        assertTrue(service.isAvailable());

        doThrow(new AmqpException("off"))
                .when(rabbitTemplate).convertAndSend(EXCHANGE, "test.routing.key", "test-message");
        assertFalse(service.isAvailable());
        assertEquals("RabbitMQ", service.getType());
    }
}
