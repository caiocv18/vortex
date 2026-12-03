package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A topologia do RabbitMQ montada à mão, sem broker: a exchange de tópicos durável com o nome configurado e o
 * binding de cada fila nela, com o padrão de routing key da fila.
 */
class RabbitMQConfigCoverageTest {

    private static final String EXCHANGE = "vortex.test.exchange";

    private static final Map<String, Function<RabbitMQConfig, Binding>> BINDINGS = Map.of(
            "movimentoEstoque", RabbitMQConfig::movimentoEstoqueBinding,
            "produtoEvents", RabbitMQConfig::produtoEventsBinding,
            "alertasEstoque", RabbitMQConfig::alertasEstoqueBinding,
            "relatoriosEvents", RabbitMQConfig::relatoriosEventsBinding,
            "auditoria", RabbitMQConfig::auditoriaBinding);

    @Test
    void exchangeIsADurableTopicExchangeWithTheConfiguredName() {
        TopicExchange exchange = rabbitConfig().vortexExchange();

        assertEquals(EXCHANGE, exchange.getName());
        assertTrue(exchange.isDurable());
        assertFalse(exchange.isAutoDelete());
    }

    @ParameterizedTest(name = "{0} → {1} com {2}")
    @CsvSource({
            "movimentoEstoque, vortex.movimento.estoque.queue, vortex.movimento.estoque.*",
            "produtoEvents,    vortex.produto.events.queue,    vortex.produto.events.*",
            "alertasEstoque,   vortex.alertas.estoque.queue,   vortex.alertas.estoque.*",
            "relatoriosEvents, vortex.relatorios.events.queue, vortex.relatorios.events.*",
            "auditoria,        vortex.auditoria.queue,         vortex.auditoria.*",
    })
    void eachQueueIsBoundToTheExchangeWithItsPattern(String binding, String fila, String routingKey) {
        Binding result = BINDINGS.get(binding).apply(rabbitConfig());

        assertEquals(fila, result.getDestination());
        assertEquals(Binding.DestinationType.QUEUE, result.getDestinationType());
        assertEquals(EXCHANGE, result.getExchange());
        assertEquals(routingKey, result.getRoutingKey());
    }

    private static RabbitMQConfig rabbitConfig() {
        RabbitMQConfig config = new RabbitMQConfig();
        ReflectionTestUtils.setField(config, "exchangeName", EXCHANGE);
        return config;
    }
}
