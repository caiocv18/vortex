package br.com.vortex.application.controller;

import br.com.vortex.application.config.PostgresContainerSupport;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link EscritaRecusadaCenarios} num PostgreSQL 18 real, com as restrições criadas pela V1 do Flyway. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("postgres")
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EscritaRecusadaPostgresIntegrationTest extends EscritaRecusadaCenarios {

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        PostgresContainerSupport.registrar(registry);
    }
}
