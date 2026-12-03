package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import io.awspring.cloud.sqs.operations.SqsOperations;
import io.awspring.cloud.sqs.operations.SqsSendOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.RETURNS_SELF;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cada envio vai à fila certa com o payload e os cabeçalhos esperados (cabeçalho nulo é omitido, porque o SQS
 * não aceita atributo nulo); só o movimento de estoque propaga a falha do SQS, a notificação e a auditoria não.
 */
class SqsProducerServiceCoverageTest {

    private SqsOperations sqsOperations;
    private SqsProducerService service;

    @BeforeEach
    void setUp() {
        sqsOperations = mock(SqsOperations.class);
        service = new SqsProducerService(sqsOperations);
        ReflectionTestUtils.setField(service, "movimentoEstoqueQueue", "fila-movimentos");
        ReflectionTestUtils.setField(service, "notificacaoEstoqueQueue", "fila-notificacoes");
        ReflectionTestUtils.setField(service, "auditoriaQueue", "fila-auditoria");
    }

    @Test
    void movementWithoutIdAndTimestampGetsBothAndGoesToItsQueue() {
        MovimentoEstoqueMessageDTO message = new MovimentoEstoqueMessageDTO();
        message.setProdutoId(7L);
        message.setTipoMovimentacao(TipoMovimentacao.ENTRADA);

        service.enviarMovimentoEstoque(message);

        assertNotNull(message.getOperationId());
        assertDoesNotThrow(() -> UUID.fromString(message.getOperationId()));
        assertNotNull(message.getTimestamp());
        SqsSendOptions<Object> options = lastSend();
        verify(options).queue("fila-movimentos");
        verify(options).payload(message);
    }

    @Test
    void movementKeepsTheIdAndTimestampItAlreadyHas() {
        LocalDateTime timestamp = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
        MovimentoEstoqueMessageDTO message = new MovimentoEstoqueMessageDTO();
        message.setOperationId("op-fixo");
        message.setTimestamp(timestamp);

        service.enviarMovimentoEstoque(message);

        assertEquals("op-fixo", message.getOperationId());
        assertSame(timestamp, message.getTimestamp());
        verify(lastSend()).payload(message);
    }

    @Test
    void movementSendFailureIsPropagatedWithItsCause() {
        IllegalStateException causa = new IllegalStateException("fila indisponível");
        when(sqsOperations.send(any())).thenThrow(causa);
        MovimentoEstoqueMessageDTO message = new MovimentoEstoqueMessageDTO();

        RuntimeException failure = assertThrows(RuntimeException.class, () -> service.enviarMovimentoEstoque(message));

        assertEquals("Falha ao enviar mensagem para SQS", failure.getMessage());
        assertSame(causa, failure.getCause());
    }

    @Test
    void lowStockNotificationCarriesProductTypeAndTimestampHeaders() {
        service.enviarNotificacaoEstoqueBaixo(5L, 3, 10);

        SqsSendOptions<Object> options = lastSend();
        verify(options).queue("fila-notificacoes");
        verify(options).payload("Estoque baixo - Produto ID: 5, Quantidade atual: 3, Mínima: 10");
        Map<String, Object> headers = headersOf(options);
        assertEquals(5L, headers.get("produtoId"));
        assertEquals("ESTOQUE_BAIXO", headers.get("tipo"));
        assertTrue(headers.containsKey("timestamp"));
    }

    @Test
    void lowStockNotificationOmitsANullProductId() {
        service.enviarNotificacaoEstoqueBaixo(null, 0, 10);

        Map<String, Object> headers = headersOf(lastSend());
        assertFalse(headers.containsKey("produtoId"));
        assertEquals("ESTOQUE_BAIXO", headers.get("tipo"));
    }

    @Test
    void lowStockNotificationFailureIsSwallowed() {
        when(sqsOperations.send(any())).thenThrow(new IllegalStateException("fila indisponível"));

        assertDoesNotThrow(() -> service.enviarNotificacaoEstoqueBaixo(5L, 3, 10));
        verify(sqsOperations).send(any());
    }

    @Test
    void auditCarriesEveryNonNullHeader() {
        service.enviarAuditoria("CRIAR", "Produto", 9L, "user-1", "detalhes");

        SqsSendOptions<Object> options = lastSend();
        verify(options).queue("fila-auditoria");
        verify(options).payload("detalhes");
        Map<String, Object> headers = headersOf(options);
        assertEquals("CRIAR", headers.get("operacao"));
        assertEquals("Produto", headers.get("entidade"));
        assertEquals(9L, headers.get("entidadeId"));
        assertEquals("user-1", headers.get("usuarioId"));
        assertTrue(headers.containsKey("timestamp"));
    }

    @Test
    void auditOmitsNullHeaders() {
        service.enviarAuditoria(null, null, null, null, "detalhes");

        Map<String, Object> headers = headersOf(lastSend());
        assertEquals(java.util.Set.of("timestamp"), headers.keySet());
    }

    @Test
    void auditFailureIsSwallowed() {
        when(sqsOperations.send(any())).thenThrow(new IllegalStateException("fila indisponível"));

        assertDoesNotThrow(() -> service.enviarAuditoria("CRIAR", "Produto", 9L, "user-1", "detalhes"));
        verify(sqsOperations).send(any());
    }

    /** Aplica o último envio a um {@link SqsSendOptions} simulado, para ver fila, payload e cabeçalhos. */
    @SuppressWarnings("unchecked")
    private SqsSendOptions<Object> lastSend() {
        ArgumentCaptor<Consumer<SqsSendOptions<Object>>> captor =
                (ArgumentCaptor<Consumer<SqsSendOptions<Object>>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Consumer.class);
        verify(sqsOperations).send(captor.capture());
        SqsSendOptions<Object> options = mock(SqsSendOptions.class, RETURNS_SELF);
        captor.getValue().accept(options);
        return options;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> headersOf(SqsSendOptions<Object> options) {
        ArgumentCaptor<Map<String, Object>> captor =
                (ArgumentCaptor<Map<String, Object>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Map.class);
        verify(options).headers(captor.capture());
        return captor.getValue();
    }
}
