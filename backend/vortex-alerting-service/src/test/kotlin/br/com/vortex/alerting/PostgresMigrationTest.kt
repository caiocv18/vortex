package br.com.vortex.alerting

import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.Movimento
import br.com.vortex.alerting.servico.RegraService
import br.com.vortex.alerting.servico.ResultadoProcessamento
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The postgres profile on a real PostgreSQL 18.6: Flyway applies V1 and V2 and Hibernate validates the entities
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

        @Test
        fun `histórico de saídas e alerta anômalo no postgres`() {
            (10L..19L).forEach { alertaService.processar(Movimento(it, 8, "Papel", 500, 495, quantidadeSaida = 5)) }

            val criado = assertIs<ResultadoProcessamento.Criado>(alertaService.processar(Movimento(20, 8, "Papel", 495, 445, 50)))

            assertEquals(NivelAlerta.SAIDA_ANOMALA, criado.alertas.single().nivel)
            assertEquals(8, criado.alertas.single().limiteSaida)
        }

        @Test
        fun `V2 sobre um banco que já tinha alertas da V1`() {
            val flyway = { alvo: String ->
                Flyway
                    .configure()
                    .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                    .schemas("migracao_v1")
                    .locations("classpath:db/migration")
                    .target(alvo)
                    .load()
            }
            flyway("1").migrate()
            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { conexao ->
                conexao.createStatement().use {
                    it.execute(
                        "INSERT INTO migracao_v1.alerta_estoque (movimento_id, produto_id, estoque_atual, quantidade_minima, " +
                            "nivel, status, criado_em) VALUES (1, 7, 3, 10, 'ABAIXO_DO_MINIMO', 'ABERTO', now())",
                    )
                    it.execute("INSERT INTO migracao_v1.movimento_processado VALUES (1, now())")
                }

                assertEquals(1, flyway("latest").migrate().migrationsExecuted)

                conexao.createStatement().use {
                    val linha = it.executeQuery("SELECT notificacao, quantidade_saida FROM migracao_v1.alerta_estoque")
                    assertTrue(linha.next())
                    assertEquals("DESLIGADA", linha.getString(1))
                    assertNull(linha.getObject(2))
                    // The same movement can now hold a second alert of another level, never two of one level
                    val outro =
                        "INSERT INTO migracao_v1.alerta_estoque (movimento_id, produto_id, estoque_atual, " +
                            "quantidade_minima, nivel, status, criado_em) VALUES (1, 7, 3, 10, '%s', 'ABERTO', now())"
                    it.execute(outro.format("SAIDA_ANOMALA"))
                    assertFailsWith<SQLException> { it.execute(outro.format("SAIDA_ANOMALA")) }
                }
            }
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
