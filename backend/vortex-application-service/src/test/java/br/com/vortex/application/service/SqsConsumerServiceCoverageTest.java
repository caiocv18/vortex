package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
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
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * O consumidor do SQS aplica a entrada e a saída ao estoque, recusa a saída sem saldo e o produto que não existe
 * (mensagem para a DLQ), devolve a falha inesperada para nova tentativa até a terceira, e os listeners de
 * notificação e de auditoria nunca deixam uma falha escapar.
 */
class SqsConsumerServiceCoverageTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(SqsConsumerService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previousLevel;

    private MovimentoEstoqueRepository movimentoRepository;
    private ProdutoRepository produtoRepository;
    private SqsProducerService producer;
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
        service = new SqsConsumerService(movimentoRepository, produtoRepository, producer);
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

        assertEquals(1, message.getTentativas());
        assertEquals(25, produto.getQuantidadeEmEstoque());
        verify(produtoRepository).save(produto);
        MovimentoEstoque movimento = savedMovement();
        assertEquals(TipoMovimentacao.ENTRADA, movimento.getTipoMovimentacao());
        assertEquals(5, movimento.getQuantidadeMovimentada());
        assertSame(produto, movimento.getProduto());
        assertNotNull(movimento.getDataMovimento());
        assertNull(movimento.getValorVenda());
        verify(producer).enviarAuditoria(eq("MOVIMENTO_PROCESSADO"), eq("MovimentoEstoque"), any(), eq("user-1"),
                eq("Movimento ENTRADA processado com sucesso. Produto: 1, Quantidade: 5"));
        verify(producer, never()).enviarNotificacaoEstoqueBaixo(anyLong(), anyInt(), anyInt());
        assertNull(message.getMotivoErro());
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
        verify(movimentoRepository).save(any(MovimentoEstoque.class));
    }

    @Test
    void saidaOfTheWholeStockIsAccepted() {
        Produto produto = produto(4);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.SAIDA, 4);

        service.processarMovimentoEstoque(message);

        assertEquals(0, produto.getQuantidadeEmEstoque());
        assertNull(message.getMotivoErro());
        verify(producer).enviarNotificacaoEstoqueBaixo(1L, 0, 10);
        assertEquals(TipoMovimentacao.SAIDA, savedMovement().getTipoMovimentacao());
    }

    /** A exceção sobe: a mensagem volta para a fila, e o redrive dela a leva para a DLQ depois das tentativas. */
    @Test
    void entradaAboveTheMaximumBalanceGoesBackToTheQueueAndSavesNothing() {
        Produto produto = produto(Integer.MAX_VALUE - 3);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.ENTRADA, 4);

        RuntimeException erro = assertThrows(RuntimeException.class, () -> service.processarMovimentoEstoque(message));

        assertEquals("O saldo do produto ID 1 passaria do máximo. Em estoque: 2147483644, a somar: 4, máximo: 2147483647",
                erro.getCause().getMessage());
        assertEquals(Integer.MAX_VALUE - 3, produto.getQuantidadeEmEstoque());
        verify(produtoRepository, never()).save(any());
        verifyNoInteractions(movimentoRepository, producer);
    }

    @Test
    void saidaWithoutEnoughStockGoesToTheDlqAndSavesNothing() {
        Produto produto = produto(3);
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto));
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.SAIDA, 4);

        assertDoesNotThrow(() -> service.processarMovimentoEstoque(message));

        assertEquals("Estoque insuficiente: Estoque insuficiente para o produto ID 1. Disponível: 3, Solicitado: 4",
                message.getMotivoErro());
        assertEquals(3, produto.getQuantidadeEmEstoque());
        verify(produtoRepository, never()).save(any());
        verifyNoInteractions(movimentoRepository, producer);
        assertLogged(Level.ERROR, "Enviando mensagem para DLQ. OperationId: op-1, Motivo: Estoque insuficiente: ");
    }

    @Test
    void unknownProductGoesToTheDlq() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.empty());
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.ENTRADA, 1);

        assertDoesNotThrow(() -> service.processarMovimentoEstoque(message));

        assertTrue(message.getMotivoErro().startsWith("Produto não encontrado: "), message.getMotivoErro());
        verify(produtoRepository, never()).save(any());
        verifyNoInteractions(movimentoRepository, producer);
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
    void unexpectedFailureBeforeTheThirdAttemptIsRethrownForRetry() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto(20)));
        IllegalStateException causa = new IllegalStateException("banco fora");
        when(produtoRepository.save(any())).thenThrow(causa);
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.ENTRADA, 1);
        message.setTentativas(1);

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> service.processarMovimentoEstoque(message));

        assertEquals("Erro temporário no processamento", failure.getMessage());
        assertSame(causa, failure.getCause());
        assertEquals(2, message.getTentativas());
        assertNull(message.getMotivoErro());
    }

    @Test
    void unexpectedFailureOnTheThirdAttemptGoesToTheDlq() {
        when(produtoRepository.buscarParaAtualizar(1L)).thenReturn(Optional.of(produto(20)));
        when(produtoRepository.save(any())).thenThrow(new IllegalStateException("banco fora"));
        MovimentoEstoqueMessageDTO message = message(TipoMovimentacao.ENTRADA, 1);
        message.setTentativas(2);

        assertDoesNotThrow(() -> service.processarMovimentoEstoque(message));

        assertEquals(3, message.getTentativas());
        assertEquals("Número máximo de tentativas excedido: banco fora", message.getMotivoErro());
        verifyNoInteractions(movimentoRepository, producer);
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

    private MovimentoEstoque savedMovement() {
        ArgumentCaptor<MovimentoEstoque> captor = ArgumentCaptor.forClass(MovimentoEstoque.class);
        verify(movimentoRepository).save(captor.capture());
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
