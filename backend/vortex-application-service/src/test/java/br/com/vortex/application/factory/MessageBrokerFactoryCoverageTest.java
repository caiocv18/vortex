package br.com.vortex.application.factory;

import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.service.KafkaProducerService;
import br.com.vortex.application.service.MessageBrokerService;
import br.com.vortex.application.service.RabbitMQProducerService;
import br.com.vortex.application.service.SnsProducerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * O NoOp não publica nada: cada método recebe o evento e não toca no produto, no movimento nem nos DTOs, e os
 * producers reais ficam intocados.
 */
class MessageBrokerFactoryCoverageTest {

    @Test
    void noOpServiceIgnoresEveryEvent() {
        KafkaProducerService kafka = mock(KafkaProducerService.class);
        RabbitMQProducerService rabbit = mock(RabbitMQProducerService.class);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("kafkaProducerService", kafka);
        beans.addBean("rabbitMQProducerService", rabbit);
        MessageBrokerFactory factory = new MessageBrokerFactory(
                beans.getBeanProvider(KafkaProducerService.class),
                beans.getBeanProvider(RabbitMQProducerService.class),
                beans.getBeanProvider(SnsProducerService.class));
        ReflectionTestUtils.setField(factory, "brokerType", "none");
        MessageBrokerService service = factory.messageBrokerService();
        Produto produto = mock(Produto.class);
        MovimentoEstoque movimento = mock(MovimentoEstoque.class);
        ProdutoDTO anteriores = mock(ProdutoDTO.class);

        service.publicarMovimentoEstoque(movimento, produto, 10, "user-1");
        service.publicarProdutoCriado(produto, "user-1");
        service.publicarProdutoAtualizado(produto, anteriores, "user-1");
        service.publicarProdutoExcluido(produto, "user-1");
        service.publicarAlertaEstoqueBaixo(produto, 5, "user-1");
        service.publicarAlertaEstoqueEsgotado(produto, "user-1");
        service.publicarAlertaEstoqueCritico(produto, 5, "user-1");
        service.publicarAuditoria("CRIAR", "Produto", 1L, "detalhes", "user-1", "OK", null);

        assertEquals("NoOp", service.getType());
        verifyNoInteractions(produto, movimento, anteriores, kafka, rabbit);
    }
}
