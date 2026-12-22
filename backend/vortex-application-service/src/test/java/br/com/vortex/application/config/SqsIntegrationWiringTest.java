package br.com.vortex.application.config;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.ReposicaoService;
import br.com.vortex.application.service.SqsConsumerService;
import br.com.vortex.application.service.SqsProducerService;
import io.awspring.cloud.sqs.listener.AbstractMessageListenerContainer;
import io.awspring.cloud.sqs.listener.ContainerOptions;
import io.awspring.cloud.sqs.listener.MessageListenerContainer;
import io.awspring.cloud.sqs.listener.MessageListenerContainerRegistry;
import io.awspring.cloud.sqs.listener.acknowledgement.handler.AcknowledgementMode;
import io.awspring.cloud.sqs.operations.SqsOperations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Com {@code sqs.enabled=true} o Spring Cloud AWS 4 monta cliente, template e os três
 * {@code @SqsListener}. Sem AWS: os listeners não iniciam e o envio vai para um mock.
 */
@SpringBootTest(properties = {
        "sqs.enabled=true",
        "sqs.processamento.assincrono.enabled=true",
        "spring.cloud.aws.sqs.listener.auto-startup=false",
        "spring.cloud.aws.credentials.access-key=test-access-key",
        "spring.cloud.aws.credentials.secret-key=test-secret-key"})
@ActiveProfiles("test")
class SqsIntegrationWiringTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MessageListenerContainerRegistry listenerRegistry;

    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;

    @Autowired
    private ReposicaoService reposicaoService;

    @Autowired
    private SqsConsumerService sqsConsumerService;

    @Autowired
    private ProdutoRepository produtoRepository;

    @MockitoBean
    private SqsOperations sqsOperations;

    @Test
    void wiresClientProducerConsumerAndTheThreeListeners() {
        assertEquals(1, context.getBeanNamesForType(SqsAsyncClient.class).length);
        assertEquals(1, context.getBeanNamesForType(SqsProducerService.class).length);
        assertEquals(1, context.getBeanNamesForType(SqsConsumerService.class).length);

        Set<String> queues = listenerRegistry.getListenerContainers().stream()
                .map(container -> (AbstractMessageListenerContainer<?, ?, ?>) container)
                .flatMap(container -> container.getQueueNames().stream())
                .collect(Collectors.toSet());
        assertEquals(Set.of("vortex-movimento-estoque-queue", "vortex-notificacao-estoque-queue", "vortex-auditoria-queue"),
                queues);
        assertFalse(listenerRegistry.getListenerContainers().stream().anyMatch(MessageListenerContainer::isRunning));
    }

    @Test
    void asyncMovementIsSentToTheQueueWithItsAuditMessage() {
        MovimentoEstoqueDTO movimento = new MovimentoEstoqueDTO();
        movimento.setProdutoId(1L);
        movimento.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        movimento.setQuantidadeMovimentada(3);

        MovimentoEstoqueDTO resposta = movimentoEstoqueService.criar(movimento, "user-1");

        // Assíncrono: ainda sem ID, o movimento é gravado pelo consumidor da fila
        assertNull(resposta.getId());
        verify(sqsOperations, times(2)).send(any());
    }

    /** É o que faz a exceção do consumidor devolver a mensagem à fila: só a que terminou sem erro é apagada. */
    @Test
    void theQueueDeletesOnlyWhatWasProcessedWithoutError() {
        assertEquals(Set.of(AcknowledgementMode.ON_SUCCESS), listenerRegistry.getListenerContainers().stream()
                .map(container -> ((AbstractMessageListenerContainer<?, ?, ?>) container).getContainerOptions())
                .map(ContainerOptions::getAcknowledgementMode)
                .collect(Collectors.toSet()));
    }

    /** O consumidor como o Spring o monta, com a transação, a trava de linha e o banco de verdade. */
    @Test
    void theConsumerRecordsTheMovementOrThrowsAndRecordsNothing() {
        int antes = saldoDoProduto2();
        MovimentoEstoqueMessageDTO saidaMaiorQueOSaldo = mensagem(TipoMovimentacao.SAIDA, antes + 1);
        assertThrows(IllegalStateException.class, () -> sqsConsumerService.processarMovimentoEstoque(saidaMaiorQueOSaldo));
        assertEquals(antes, saldoDoProduto2());

        sqsConsumerService.processarMovimentoEstoque(mensagem(TipoMovimentacao.ENTRADA, 3));
        assertEquals(antes + 3, saldoDoProduto2());
        sqsConsumerService.processarMovimentoEstoque(mensagem(TipoMovimentacao.SAIDA, 3));
        assertEquals(antes, saldoDoProduto2());
    }

    private int saldoDoProduto2() {
        return produtoRepository.findById(2L).orElseThrow().getQuantidadeEmEstoque();
    }

    private static MovimentoEstoqueMessageDTO mensagem(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueMessageDTO mensagem = new MovimentoEstoqueMessageDTO();
        mensagem.setOperationId("op-1");
        mensagem.setProdutoId(2L);
        mensagem.setTipoMovimentacao(tipo);
        mensagem.setQuantidadeMovimentada(quantidade);
        return mensagem;
    }

    /** A reposição precisa do id do movimento, que a fila não devolve: grava na hora mesmo com a fila ligada. */
    @Test
    void aReplenishmentIsWrittenAtOnceEvenWithTheQueueOn() {
        assertNotNull(reposicaoService.repor(1L, 3, "motivo", "sqs-ligado", "user-1").movimentoId());
    }
}
