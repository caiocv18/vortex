package br.com.vortex.application.service;

import br.com.vortex.application.config.PostgresContainerSupport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link MovimentoRepetidoCenarios} num PostgreSQL 18 real, com a tabela criada pela V4 do Flyway. */
@SpringBootTest
@ActiveProfiles("postgres")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MovimentoRepetidoPostgresIntegrationTest extends MovimentoRepetidoCenarios {

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registry) {
        PostgresContainerSupport.registrar(registry);
    }
}
