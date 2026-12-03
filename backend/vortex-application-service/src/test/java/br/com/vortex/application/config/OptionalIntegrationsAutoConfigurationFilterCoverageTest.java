package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** O filtro não descarta nada quando não tem como decidir: nome nulo ou ambiente ainda não injetado. */
class OptionalIntegrationsAutoConfigurationFilterCoverageTest {

    private static final String KAFKA = "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration";

    @Test
    void keepsANullCandidate() {
        OptionalIntegrationsAutoConfigurationFilter filter = new OptionalIntegrationsAutoConfigurationFilter();
        filter.setEnvironment(new MockEnvironment());

        assertTrue(filter.isEnabled(null));
        // Controle: com o mesmo ambiente, o Kafka sem a flag sai
        assertFalse(filter.isEnabled(KAFKA));
    }

    @Test
    void keepsEverythingBeforeTheEnvironmentIsSet() {
        OptionalIntegrationsAutoConfigurationFilter filter = new OptionalIntegrationsAutoConfigurationFilter();

        assertTrue(filter.isEnabled(KAFKA));
    }
}
