package br.com.vortex.application.service;

import br.com.vortex.application.config.PostgresContainerSupport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link ReposicaoCenarios} num PostgreSQL 18 real, com a tabela criada pela V3 do Flyway. */
@SpringBootTest
@ActiveProfiles("postgres")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReposicaoPostgresIntegrationTest extends ReposicaoCenarios {

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        PostgresContainerSupport.registrar(registry);
    }
}
