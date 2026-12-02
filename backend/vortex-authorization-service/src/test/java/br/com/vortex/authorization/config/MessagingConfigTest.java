package br.com.vortex.authorization.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Teste unitário (sem Quarkus) do produtor de MessagingProperties: os valores lidos da configuração
 * chegam ao bean pelos getters, que são o único caminho que o client proxy do CDI repassa.
 */
class MessagingConfigTest {

    @Test
    @DisplayName("The produced properties expose the configured flag and routing key")
    void producedPropertiesCarryTheConfiguredValues() {
        MessagingConfig config = new MessagingConfig();
        config.eventEnabled = true;
        config.routingKey = "auth-test-key";

        MessagingConfig.MessagingProperties properties = config.messagingProperties();

        assertTrue(properties.isEventEnabled());
        assertEquals("auth-test-key", properties.getRoutingKey());
    }

    @Test
    @DisplayName("Events stay off when the flag is false")
    void producedPropertiesKeepEventsOff() {
        MessagingConfig config = new MessagingConfig();
        config.eventEnabled = false;
        config.routingKey = "auth";

        MessagingConfig.MessagingProperties properties = config.messagingProperties();

        assertFalse(properties.isEventEnabled());
        assertEquals("auth", properties.getRoutingKey());
    }
}
