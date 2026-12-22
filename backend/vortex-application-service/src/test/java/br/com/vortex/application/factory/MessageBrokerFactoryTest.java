package br.com.vortex.application.factory;

import br.com.vortex.application.service.KafkaProducerService;
import br.com.vortex.application.service.MessageBrokerService;
import br.com.vortex.application.service.RabbitMQProducerService;
import br.com.vortex.application.service.SnsProducerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

/**
 * A escolha do broker. Sem a flag do broker escolhido, ou sem o bean dele (o que acontece sem perfil de
 * mensageria, porque os producers são {@code @ConditionalOnProperty}), o serviço é o NoOp: nada publica e
 * {@code isAvailable()} é falso, então o MovimentoEstoqueService nem monta os eventos. O caso de ponta a ponta
 * no perfil {@code test} é o {@code OptionalIntegrationsGatingTest}.
 */
class MessageBrokerFactoryTest {

    @ParameterizedTest(name = "tipo={0}, kafka={1}, rabbitmq={2}, beans={3} → NoOp")
    @CsvSource({
            "kafka,    false, false, false",
            "kafka,    false, false, true",
            "kafka,    true,  false, false",
            "rabbitmq, false, false, true",
            "rabbitmq, false, true,  false",
            "none,     true,  true,  true",
            "outro,    false, false, false",
            "sns,      true,  true,  false",
    })
    void fallsBackToNoOp(String type, boolean kafkaEnabled, boolean rabbitmqEnabled, boolean withBeans) {
        MessageBrokerService service = factory(type, kafkaEnabled, rabbitmqEnabled, withBeans).messageBrokerService();

        assertEquals("NoOp", service.getType());
        assertFalse(service.isAvailable());
    }

    @ParameterizedTest(name = "tipo={0} com flag e bean → o producer dele")
    @CsvSource({"kafka", "KAFKA", "rabbitmq"})
    void picksTheEnabledProducer(String type) {
        MessageBrokerFactory factory = factory(type, true, true, true);

        Object expected = ReflectionTestUtils.getField(factory,
                type.equalsIgnoreCase("kafka") ? "kafkaProducerService" : "rabbitMQProducerService");
        assertSame(expected, factory.messageBrokerService());
    }

    @Test
    void snsComOBeanDoBrokerUsaOSns() {
        MessageBrokerFactory factory = factory("sns", false, false, true);

        assertSame(ReflectionTestUtils.getField(factory, "snsProducerService"), factory.messageBrokerService());
    }

    private static MessageBrokerFactory factory(String type, boolean kafkaEnabled, boolean rabbitmqEnabled,
                                                boolean withBeans) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (withBeans) {
            beans.addBean("kafkaProducerService", mock(KafkaProducerService.class));
            beans.addBean("rabbitMQProducerService", mock(RabbitMQProducerService.class));
            beans.addBean("snsProducerService", mock(SnsProducerService.class));
        }
        MessageBrokerFactory factory = new MessageBrokerFactory(
                beans.getBeanProvider(KafkaProducerService.class),
                beans.getBeanProvider(RabbitMQProducerService.class),
                beans.getBeanProvider(SnsProducerService.class));
        ReflectionTestUtils.setField(factory, "brokerType", type);
        ReflectionTestUtils.setField(factory, "kafkaEnabled", kafkaEnabled);
        ReflectionTestUtils.setField(factory, "rabbitmqEnabled", rabbitmqEnabled);
        return factory;
    }
}
