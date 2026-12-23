package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Cada evento de negócio vai ao seu tópico com a chave do produto (ou da entidade auditada), e nenhuma falha
 * do Kafka derruba a operação que o publicou.
 */
class KafkaProducerServiceTest {

    private KafkaTemplate<String, Object> kafkaTemplate;
    private KafkaProducerService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        kafkaTemplate = mock(KafkaTemplate.class);
        service = new KafkaProducerService(kafkaTemplate);
        ReflectionTestUtils.setField(service, "kafkaEnabled", true);
        ReflectionTestUtils.setField(service, "fallbackEnabled", true);
        ReflectionTestUtils.setField(service, "movimentoEstoqueTopic", "movimentos");
        ReflectionTestUtils.setField(service, "produtoEventsTopic", "produtos");
        ReflectionTestUtils.setField(service, "alertasEstoqueTopic", "alertas");
        ReflectionTestUtils.setField(service, "auditoriaTopic", "auditoria");
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(new CompletableFuture<>());
    }

    /** Os valores do evento são de uma unidade. Descontar o custo de todas do preço de uma fazia da venda um prejuízo. */
    @Test
    void saleMovementCarriesTheProfitOfAllItsUnits() {
        MovimentoEstoque saida = movimento(TipoMovimentacao.SAIDA, new BigDecimal("1.62"));

        service.publicarMovimentoEstoque(saida, produto(), 60, "alice");

        MovimentoEstoqueEventDTO event = assertInstanceOf(MovimentoEstoqueEventDTO.class, sent("movimentos", "produto-7"));
        // 10 unidades compradas a 1,20 e vendidas a 1,62
        assertEquals(new BigDecimal("1.62"), event.getValorVenda());
        assertEquals(new BigDecimal("1.20"), event.getValorFornecedor());
        assertEquals(new BigDecimal("4.20"), event.getLucro());
    }

    @Test
    void movementWithoutASaleValueHasNoProfit() {
        service.publicarMovimentoEstoque(movimento(TipoMovimentacao.SAIDA, null), produto(), 60, "alice");
        service.publicarMovimentoEstoque(movimento(TipoMovimentacao.ENTRADA, new BigDecimal("50.00")), produto(), 60, "alice");

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(2)).send(eq("movimentos"), eq("produto-7"), events.capture());
        events.getAllValues().forEach(e -> assertNull(((MovimentoEstoqueEventDTO) e).getLucro()));
    }

    @Test
    void productEventsCarryTheActionAndThePreviousData() {
        ProdutoDTO anterior = new ProdutoDTO();

        service.publicarProdutoCriado(produto(), "alice");
        service.publicarProdutoAtualizado(produto(), anterior, "alice");
        service.publicarProdutoExcluido(produto(), "alice");

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(3)).send(eq("produtos"), eq("produto-7"), events.capture());
        ProdutoEventDTO criado = (ProdutoEventDTO) events.getAllValues().get(0);
        ProdutoEventDTO atualizado = (ProdutoEventDTO) events.getAllValues().get(1);
        ProdutoEventDTO excluido = (ProdutoEventDTO) events.getAllValues().get(2);
        assertEquals("CREATED", criado.getAction());
        assertEquals(1L, criado.getTipoProdutoId());
        assertEquals("Papelaria", criado.getTipoProdutoNome());
        assertEquals("UPDATED", atualizado.getAction());
        assertSame(anterior, atualizado.getDadosAnteriores());
        assertEquals("DELETED", excluido.getAction());
        assertEquals("alice", excluido.getUserId());
    }

    @Test
    void stockAlertsCarryPriorityMessageAndUrgency() {
        service.publicarAlertaEstoqueBaixo(produto(), 5, "alice");
        service.publicarAlertaEstoqueEsgotado(produto(), "alice");
        service.publicarAlertaEstoqueCritico(produto(), 5, "alice");

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, times(3)).send(eq("alertas"), eq("alerta-produto-7"), events.capture());
        AlertaEstoqueEventDTO baixo = (AlertaEstoqueEventDTO) events.getAllValues().get(0);
        AlertaEstoqueEventDTO esgotado = (AlertaEstoqueEventDTO) events.getAllValues().get(1);
        AlertaEstoqueEventDTO critico = (AlertaEstoqueEventDTO) events.getAllValues().get(2);
        assertEquals("ESTOQUE_BAIXO", baixo.getTipoAlerta());
        assertEquals("MEDIUM", baixo.getPrioridade());
        assertEquals("Estoque baixo detectado para o produto: Caneta azul", baixo.getMensagem());
        assertFalse(baixo.getAcaoImediata());
        assertEquals("ESTOQUE_ESGOTADO", esgotado.getTipoAlerta());
        assertEquals(0, esgotado.getQuantidadeMinima());
        assertEquals("Produto esgotado: Caneta azul", esgotado.getMensagem());
        assertTrue(esgotado.getAcaoImediata());
        assertEquals("CRITICAL", critico.getPrioridade());
        assertEquals("Papelaria", critico.getTipoProduto());
        assertEquals("alice", critico.getUserId());
    }

    @Test
    void auditEventGoesUnderTheEntityKey() {
        service.publicarAuditoria("CREATE", "Produto", 7L, "detalhes", "alice", "SUCCESS", null);

        AuditoriaEventDTO event = assertInstanceOf(AuditoriaEventDTO.class, sent("auditoria", "auditoria-Produto-7"));
        assertEquals("CREATE", event.getAcao());
        assertEquals("detalhes", event.getDetalhes());
        assertEquals("SUCCESS", event.getResultado());
        assertNull(event.getMensagemErro());
    }

    @Test
    void disabledKafkaPublishesNothing() {
        ReflectionTestUtils.setField(service, "kafkaEnabled", false);

        service.publicarMovimentoEstoque(movimento(TipoMovimentacao.ENTRADA, null), produto(), 0, "alice");
        service.publicarProdutoCriado(produto(), "alice");
        service.publicarAlertaEstoqueBaixo(produto(), 5, "alice");
        service.publicarAuditoria("CREATE", "Produto", 7L, null, "alice", "SUCCESS", null);

        verifyNoInteractions(kafkaTemplate);
        assertFalse(service.isAvailable());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sendThatFailsLaterNeverReachesTheCaller(boolean fallback) {
        ReflectionTestUtils.setField(service, "fallbackEnabled", fallback);
        CompletableFuture<SendResult<String, Object>> future = new CompletableFuture<>();
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(future);

        service.publicarProdutoCriado(produto(), "alice");

        assertDoesNotThrow(() -> future.completeExceptionally(new IllegalStateException("broker caiu")));
    }

    @Test
    void sendThatSucceedsLaterIsOnlyLogged() {
        CompletableFuture<SendResult<String, Object>> future = new CompletableFuture<>();
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenReturn(future);

        service.publicarProdutoCriado(produto(), "alice");

        assertDoesNotThrow(() -> future.complete(null));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sendThatFailsAtOnceNeverFailsTheOperation(boolean fallback) {
        // Sem fallback o envio lança IllegalStateException; a publicação a registra e a operação segue
        ReflectionTestUtils.setField(service, "fallbackEnabled", fallback);
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenThrow(new IllegalStateException("sem broker"));

        assertDoesNotThrow(() -> service.publicarAuditoria("DELETE", "Produto", 7L, null, "alice", "ERROR", "falhou"));
    }

    @Test
    void availabilityFollowsATestSend() {
        assertTrue(service.isAvailable());

        when(kafkaTemplate.send("test-topic", "test-key", "test-message")).thenThrow(new IllegalStateException("off"));
        assertFalse(service.isAvailable());
        assertEquals("Kafka", service.getType());
    }

    @Test
    void unsentEventLeavesTheTemplateUntouched() {
        Produto semTipo = produto();
        semTipo.setTipoProduto(null);
        ReflectionTestUtils.setField(service, "fallbackEnabled", false);

        assertDoesNotThrow(() -> service.publicarAlertaEstoqueCritico(semTipo, 5, "alice"));

        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    private Object sent(String topic, String key) {
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(topic), eq(key), event.capture());
        return event.getValue();
    }

    static Produto produto() {
        TipoProduto tipo = new TipoProduto();
        tipo.setId(1L);
        tipo.setNome("Papelaria");
        Produto produto = new Produto();
        produto.setId(7L);
        produto.setDescricao("Caneta azul");
        produto.setValorFornecedor(new BigDecimal("1.20"));
        produto.setQuantidadeEmEstoque(50);
        produto.setTipoProduto(tipo);
        return produto;
    }

    static MovimentoEstoque movimento(TipoMovimentacao tipo, BigDecimal valorVenda) {
        MovimentoEstoque movimento = new MovimentoEstoque();
        movimento.setId(101L);
        movimento.setTipoMovimentacao(tipo);
        movimento.setQuantidadeMovimentada(10);
        movimento.setValorVenda(valorVenda);
        return movimento;
    }
}
