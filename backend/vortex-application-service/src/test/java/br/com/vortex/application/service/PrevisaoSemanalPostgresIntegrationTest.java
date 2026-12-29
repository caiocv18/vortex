package br.com.vortex.application.service;

import br.com.vortex.application.config.PostgresContainerSupport;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link PrevisaoSemanalCenarios} num PostgreSQL 18 real, com a tabela criada pela V6 do Flyway. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("postgres")
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PrevisaoSemanalPostgresIntegrationTest extends PrevisaoSemanalCenarios {

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        PostgresContainerSupport.registrar(registry);
    }
}
