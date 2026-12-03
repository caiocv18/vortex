package br.com.vortex.application.config;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * As fábricas de Kafka que o {@link MessagingJsonConvertersTest} não exercita, montadas à mão e sem broker: o
 * template, os containers de listener (JSON com ack manual e o de strings) e o consumer de strings, que usa um
 * grupo próprio.
 */
class KafkaConfigCoverageTest {

    private static final String BOOTSTRAP = "kafka.test:9092";
    private static final String GROUP = "vortex-test-group";

    @Test
    void templateUsesTheProducerConfiguration() {
        KafkaTemplate<String, Object> template = kafkaConfig().kafkaTemplate();

        assertEquals(BOOTSTRAP, template.getProducerFactory().getConfigurationProperties()
                .get("bootstrap.servers"));
    }

    @Test
    void jsonListenerFactoryAcksManuallyWithThreeConsumers() {
        ConcurrentKafkaListenerContainerFactory<String, Object> factory = kafkaConfig().kafkaListenerContainerFactory();

        assertEquals(ContainerProperties.AckMode.MANUAL_IMMEDIATE, factory.getContainerProperties().getAckMode());
        assertEquals(3000L, factory.getContainerProperties().getPollTimeout());
        assertEquals(3, ReflectionTestUtils.getField(factory, "concurrency"));
        assertEquals(JacksonJsonDeserializer.class, factory.getConsumerFactory().getConfigurationProperties()
                .get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG));
    }

    @Test
    void stringConsumerFactoryReadsStringsInItsOwnGroup() {
        Map<String, Object> props = kafkaConfig().stringConsumerFactory().getConfigurationProperties();

        assertEquals(BOOTSTRAP, props.get(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG));
        assertEquals(GROUP + "-string", props.get(ConsumerConfig.GROUP_ID_CONFIG));
        assertEquals(StringDeserializer.class, props.get(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG));
        assertEquals(StringDeserializer.class, props.get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG));
        assertEquals("earliest", props.get(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG));
    }

    @Test
    void stringListenerFactoryUsesTheStringConsumer() {
        ConsumerFactory<? super String, ? super String> consumerFactory =
                kafkaConfig().stringKafkaListenerContainerFactory().getConsumerFactory();

        assertEquals(StringDeserializer.class, consumerFactory.getConfigurationProperties()
                .get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG));
        assertEquals(GROUP + "-string", consumerFactory.getConfigurationProperties()
                .get(ConsumerConfig.GROUP_ID_CONFIG));
    }

    private static KafkaConfig kafkaConfig() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", BOOTSTRAP);
        ReflectionTestUtils.setField(config, "groupId", GROUP);
        return config;
    }
}
