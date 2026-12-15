package br.com.vortex.application.service;

import br.com.vortex.application.dto.ConfiguracaoMensageriaDTO;
import br.com.vortex.application.factory.MessageBrokerFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** Com as propriedades reais de cada perfil e a escolha real do {@link MessageBrokerFactory}; só os producers são mocks. */
class ConfiguracaoMensageriaServiceTest {

    @ParameterizedTest(name = "perfil {0}")
    @CsvSource({"dev, NoOp, false, false, false", "'dev,kafka', Kafka, false, true, false",
            "'dev,rabbitmq', RabbitMQ, true, false, false", "'dev,sqs', NoOp, false, false, true"})
    void dizOBrokerEmUsoEmCadaPerfilSemFalarComEle(String perfis, String broker, boolean rabbit, boolean kafka,
                                                   boolean sqs) {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.profiles.active=" + perfis)
                .withUserConfiguration(Producers.class, MessageBrokerFactory.class, ConfiguracaoMensageriaService.class)
                .run(contexto -> {
                    assertThat(contexto.getBean(ConfiguracaoMensageriaService.class).ler())
                            .isEqualTo(new ConfiguracaoMensageriaDTO(broker, rabbit, kafka, sqs));

                    KafkaProducerService kafkaProducer = contexto.getBean(KafkaProducerService.class);
                    RabbitMQProducerService rabbitProducer = contexto.getBean(RabbitMQProducerService.class);
                    verify(kafkaProducer, times(kafka ? 1 : 0)).getType();
                    verify(rabbitProducer, times(rabbit ? 1 : 0)).getType();
                    verifyNoMoreInteractions(kafkaProducer, rabbitProducer);
                });
    }

    /** Em {@code @Bean}, e não em {@code withBean}: este avaliaria o {@code @ConditionalOnProperty} da classe cedo demais. */
    @Configuration(proxyBeanMethods = false)
    static class Producers {

        @Bean
        KafkaProducerService kafkaProducerService() {
            KafkaProducerService producer = mock(KafkaProducerService.class);
            doReturn("Kafka").when(producer).getType();
            return producer;
        }

        @Bean
        RabbitMQProducerService rabbitMQProducerService() {
            RabbitMQProducerService producer = mock(RabbitMQProducerService.class);
            doReturn("RabbitMQ").when(producer).getType();
            return producer;
        }
    }
}
