package br.com.vortex.alerting

import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.Movimento
import br.com.vortex.alerting.servico.RegraService
import br.com.vortex.alerting.servico.ResultadoProcessamento
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.UUID
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * The postgres profile on a real PostgreSQL 18.6: Flyway applies V1 and Hibernate validates the entities
 * against it (ddl-auto=validate). Fails without Docker instead of skipping, like the app's Postgres tests.
 */
@SpringBootTest
@ActiveProfiles("postgres")
class PostgresMigrationTest
    @Autowired
    constructor(
        private val alertaService: AlertaService,
        private val regraService: RegraService,
    ) {
        @Test
        fun `schema do flyway aceita o fluxo completo`() {
            regraService.definir(7, 10)

            assertIs<ResultadoProcessamento.Criado>(alertaService.processar(Movimento(1, 7, "Caneta", 12, 0)))
            assertSame(ResultadoProcessamento.Duplicado, alertaService.processar(Movimento(1, 7, "Caneta", 12, 0)))
        }

        companion object {
            private val postgres =
                PostgreSQLContainer("postgres:18.6-alpine")
                    .withDatabaseName("vortex_alertas")
                    .withPassword(UUID.randomUUID().toString())
                    .apply { start() }

            @JvmStatic
            @DynamicPropertySource
            fun banco(registry: DynamicPropertyRegistry) {
                registry.add("ALERTING_DB_URL", postgres::getJdbcUrl)
                registry.add("ALERTING_DB_USERNAME", postgres::getUsername)
                registry.add("ALERTING_DB_PASSWORD", postgres::getPassword)
            }
        }
    }
