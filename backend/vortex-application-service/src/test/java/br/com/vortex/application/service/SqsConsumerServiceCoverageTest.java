package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * O consumidor do SQS aplica a entrada e a saída ao estoque e deixa subir toda falha, sem gravar nada: é a exceção que
 * faz a mensagem voltar para a fila e, depois da terceira recepção sem sucesso, ir para a DLQ. O movimento gravado sai
 * no broker como o do caminho síncrono. Os listeners de notificação e de auditoria nunca deixam uma falha escapar.
 */
class SqsConsumerServiceCoverageTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(SqsConsumerService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    private MovimentoEstoqueRepository movimentoRepository;
    private ProdutoRepository produtoRepository;
    private SqsProducerService producer;
    private MessageBrokerService broker;
    private SqsConsumerService service;

    @BeforeEach
    void setUp() {
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);

        movimentoRepository = mock(MovimentoEstoqueRepository.class);
        produtoRepository = mock(ProdutoRepository.class);
        producer = mock(SqsProducerService.class);
        broker = mock(MessageBrokerService.class);
        when(broker.isAvailable()).thenReturn(true);
        service = new SqsConsumerService(movimentoRepository, produtoRepository, producer,
                new MovimentoEstoqueService(movimentoRepository, produtoRepository,
                        new StaticListableBeanFactory().getBeanProvider(SqsProducerService.class), broker, false));
        when(movimentoRepository.marcarOperacao(eq("op-1"), any())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    void entradaAddsToStockAndSavesTheMovementWithoutSaleValue() {
        Produto produto = produto(20);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.ENTRADA, 5);

        service.processarMovimentoEstoque(message);

        assertEquals(25, produto.getQuantidadeEmEstoque());
        verify(produtoRepository).save(produto);
        MovimentoEstoque movimento = savedMovement();
        assertEquals(TipoMovimentacao.ENTRADA, movimento.getTipoMovimentacao());
        assertEquals(5, movimento.getQuantidadeMovimentada());
        assertSame(produto, movimento.getProduto());
        assertEquals(movimento.getDataMovimento().truncatedTo(ChronoUnit.MICROS), movimento.getDataMovimento());
        assertNull(movimento.getValorVenda());
        verify(producer).enviarAuditoria(eq("MOVIMENTO_PROCESSADO"), eq("MovimentoEstoque"), any(), eq("user-1"),
                eq("Movimento ENTRADA processado com sucesso. Produto: 1, Quantidade: 5"));
        verify(producer, never()).enviarNotificacaoEstoqueBaixo(anyLong(), anyInt(), anyInt());
    }

    @Test
    void saidaKeepingTenOrMoreSubtractsAndPricesWithoutLowStockAlert() {
        Produto produto = produto(20);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        service.processarMovimentoEstoque(message(TipoMovimentacao.SAIDA, 10));

        assertEquals(10, produto.getQuantidadeEmEstoque());
        assertEquals(new BigDecimal("13.50"), savedMovement().getValorVenda());
        verify(producer, never()).enviarNotificacaoEstoqueBaixo(anyLong(), anyInt(), anyInt());
        verify(producer).enviarAuditoria(eq("MOVIMENTO_PROCESSADO"), eq("MovimentoEstoque"), any(), eq("user-1"),
                eq("Movimento SAIDA processado com sucesso. Produto: 1, Quantidade: 10"));
    }

    @Test
    void saidaLeavingLessThanTenSendsTheLowStockAlert() {
        Produto produto = produto(20);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        service.processarMovimentoEstoque(message(TipoMovimentacao.SAIDA, 11));

        assertEquals(9, produto.getQuantidadeEmEstoque());
        verify(producer).enviarNotificacaoEstoqueBaixo(1L, 9, 10);
        verify(movimentoRepository).saveAndFlush(any(MovimentoEstoque.class));
    }

    /** O alerting vive deste evento: sem ele, a saída pela fila nunca vira alerta. */
    @Test
    void theSavedMovementIsPublishedWithTheStockBeforeItAndTheUserOfTheMessage() {
        Produto produto = produto(20);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        service.processarMovimentoEstoque(message(TipoMovimentacao.SAIDA, 11));

        MovimentoEstoque movimento = savedMovement();
        InOrder ordem = inOrder(movimentoRepository, broker);
        ordem.verify(movimentoRepository).saveAndFlush(movimento);
        ordem.verify(broker).publicarMovimentoEstoque(movimento, produto, 20, "user-1");
        ordem.verify(broker).publicarAlertaEstoqueBaixo(produto, 10, "user-1");
        ordem.verify(broker).publicarAuditoria(eq("MOVIMENTO_CRIADO"), eq("MovimentoEstoque"), any(),
                eq("Movimento SAIDA criado. Produto: 1, Quantidade: 11"), eq("user-1"), eq("SUCCESS"), isNull());
    }

    @Test
    void saidaOfTheWholeStockIsAccepted() {
        Produto produto = produto(4);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        service.processarMovimentoEstoque(message(TipoMovimentacao.SAIDA, 4));

        assertEquals(0, produto.getQuantidadeEmEstoque());
        verify(producer).enviarNotificacaoEstoqueBaixo(1L, 0, 10);
        assertEquals(TipoMovimentacao.SAIDA, savedMovement().getTipoMovimentacao());
    }

    @Test
    void entradaAboveTheMaximumBalanceGoesBackToTheQueueAndSavesNothing() {
        Produto produto = produto(Integer.MAX_VALUE - 3);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        Throwable causa = causeOfTheReturnToTheQueue(message(TipoMovimentacao.ENTRADA, 4));

        assertEquals("O saldo do produto ID 1 passaria do máximo. Em estoque: 2147483644, a somar: 4, máximo: 2147483647",
                causa.getMessage());
        assertEquals(Integer.MAX_VALUE - 3, produto.getQuantidadeEmEstoque());
        verify(produtoRepository, never()).save(any());
        assertNoMovementAndNoMessage();
    }

    /** Engolir a recusa apagaria da fila um movimento que a API aceitou com 201. */
    @Test
    void saidaWithoutEnoughStockGoesBackToTheQueueAndSavesNothing() {
        Produto produto = produto(3);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        Throwable causa = causeOfTheReturnToTheQueue(message(TipoMovimentacao.SAIDA, 4));

        assertEquals("Estoque insuficiente para o produto ID 1. Disponível: 3, Solicitado: 4", causa.getMessage());
        assertEquals(3, produto.getQuantidadeEmEstoque());
        verify(produtoRepository, never()).save(any());
        assertNoMovementAndNoMessage();
    }

    @Test
    void unknownProductGoesBackToTheQueue() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.empty());

        Throwable causa = causeOfTheReturnToTheQueue(message(TipoMovimentacao.ENTRADA, 1));

        assertInstanceOf(ResourceNotFoundException.class, causa);
        verify(produtoRepository, never()).save(any());
        assertNoMovementAndNoMessage();
    }

    @Test
    void movementWithoutTypeLeavesTheStockAsItIs() {
        Produto produto = produto(20);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));

        service.processarMovimentoEstoque(message(null, 5));

        assertEquals(20, produto.getQuantidadeEmEstoque());
        MovimentoEstoque movimento = savedMovement();
        assertNull(movimento.getTipoMovimentacao());
        assertNull(movimento.getValorVenda());
        verify(producer, never()).enviarNotificacaoEstoqueBaixo(anyLong(), anyInt(), anyInt());
    }

    @Test
    void unexpectedFailureGoesBackToTheQueueWithItsCause() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto(20)));
        IllegalStateException bancoFora = new IllegalStateException("banco fora");
        when(produtoRepository.save(any())).thenThrow(bancoFora);

        assertSame(bancoFora, causeOfTheReturnToTheQueue(message(TipoMovimentacao.ENTRADA, 1)));

        assertNoMovementAndNoMessage();
    }

    /** Terminar sem erro é o que tira a mensagem repetida da fila. */
    @Test
    void repeatedMessageEndsWithoutTouchingTheStock() {
        when(movimentoRepository.marcarOperacao(eq("op-1"), any())).thenReturn(0);

        service.processarMovimentoEstoque(message(TipoMovimentacao.SAIDA, 11));

        verifyNoInteractions(produtoRepository);
        assertNoMovementAndNoMessage();
        assertLogged(Level.WARN, "Mensagem repetida, descartada: a operação já foi processada. "
                + "MovimentoEstoqueMessageDTO(operationId=op-1, ");
    }

    /** A recusa do banco vem antes dos avisos: a cada nova tentativa eles sairiam de novo, de um movimento que não existe. */
    @Test
    void saidaTheDatabaseRefusesSendsNoAlertAndNoAudit() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto(20)));
        DataIntegrityViolationException recusa = new DataIntegrityViolationException("recusado");
        when(movimentoRepository.saveAndFlush(any())).thenThrow(recusa);

        assertSame(recusa, causeOfTheReturnToTheQueue(message(TipoMovimentacao.SAIDA, 11)));

        verifyNoInteractions(producer, broker);
    }

    @Test
    void lowStockNotificationIsLoggedAsWarning() {
        service.processarNotificacaoEstoque("pouco estoque", 1L, "ESTOQUE_BAIXO");

        assertLogged(Level.WARN, "ALERTA: Estoque baixo detectado - pouco estoque");
    }

    @Test
    void soldOutNotificationIsLoggedAsError() {
        service.processarNotificacaoEstoque("acabou", 1L, "PRODUTO_ESGOTADO");

        assertLogged(Level.ERROR, "CRÍTICO: Produto esgotado - acabou");
    }

    @Test
    void otherNotificationIsLoggedAsGeneric() {
        service.processarNotificacaoEstoque("aviso", null, "OUTRO");

        assertLogged(Level.INFO, "Notificação genérica: aviso");
    }

    @Test
    void notificationWithoutTypeIsLoggedAndNotThrown() {
        assertDoesNotThrow(() -> service.processarNotificacaoEstoque("sem tipo", 1L, null));

        assertLogged(Level.ERROR, "Erro ao processar notificação de estoque. Produto: 1, Erro: ");
    }

    @Test
    void auditDetailsAreLogged() {
        service.processarAuditoria("detalhes", "CRIAR", "Produto", 9L, "user-1");

        assertLogged(Level.INFO, "Processando auditoria. Operação: CRIAR, Entidade: Produto, ID: 9, Usuário: user-1");
        assertLogged(Level.DEBUG, "Detalhes da auditoria: detalhes");
    }

    private static Produto produto(int estoque) {
        Produto produto = new Produto();
        produto.setId(1L);
        produto.setDescricao("Produto teste");
        produto.setValorFornecedor(new BigDecimal("10.00"));
        produto.setQuantidadeEmEstoque(estoque);
        return produto;
    }

    private static MovimentoEstoqueMessageDTO message(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueMessageDTO message = new MovimentoEstoqueMessageDTO();
        message.setOperationId("op-1");
        message.setProdutoId(1L);
        message.setTipoMovimentacao(tipo);
        message.setQuantidadeMovimentada(quantidade);
        message.setUsuarioId("user-1");
        return message;
    }

    /** A exceção leva o operationId, que é como se acha no log o motivo de uma mensagem da DLQ. */
    private Throwable causeOfTheReturnToTheQueue(MovimentoEstoqueMessageDTO message) {
        IllegalStateException erro = assertThrows(IllegalStateException.class, () -> service.processarMovimentoEstoque(message));
        assertEquals("Movimento não processado. OperationId: op-1", erro.getMessage());
        return erro.getCause();
    }

    private void assertNoMovementAndNoMessage() {
        verify(movimentoRepository, never()).saveAndFlush(any());
        verifyNoInteractions(producer, broker);
    }

    private MovimentoEstoque savedMovement() {
        ArgumentCaptor<MovimentoEstoque> captor = ArgumentCaptor.forClass(MovimentoEstoque.class);
        verify(movimentoRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    private void assertLogged(Level level, String prefix) {
        List<String> mensagens = appender.list.stream()
                .filter(event -> event.getLevel() == level)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertTrue(mensagens.stream().anyMatch(m -> m.startsWith(prefix)), () -> level + " " + prefix + " in " + mensagens);
    }
}
