package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O perfil {@code perf} (sempre depois do {@code postgres}) soma a location {@code db/perf} ao Flyway, e a
 * {@code V1000} troca os dados de exemplo por 2.000 produtos e 20.000 movimentos gerados por aritmética, sem
 * {@code random()}: a carga do k6 (load/) mede sempre o mesmo banco. As somas de controle abaixo são o que prova
 * isso; mudou o seed, mudam elas, e a linha de base de docs/performance deixa de valer.
 *
 * <p>O teste roda num banco próprio, {@code vortex_perf}, no mesmo container dos outros testes de PostgreSQL: no
 * banco {@code vortex} a V1000 apagaria os 20 produtos que o {@link PostgresProfileIntegrationTest} espera e ficaria
 * no histórico do Flyway como migração que o perfil {@code postgres} sozinho não conhece. A URL entra por
 * {@code spring.datasource.url}, e não por {@code VORTEX_DB_URL}, para não depender da ordem entre este
 * {@code @DynamicPropertySource} e o da classe-mãe.
 */
@SpringBootTest
@ActiveProfiles({"postgres", "perf"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PerfProfileSeedTest extends PostgresContainerSupport {

    private static final String PERF_DATABASE = "vortex_perf";

    static {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + PERF_DATABASE);
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void perfDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + PERF_DATABASE));
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void flywayAppliesThePerfSeedAfterTheDemoMigrations() {
        assertEquals(PERF_DATABASE, jdbc.queryForObject("SELECT current_database()", String.class));
        assertEquals(List.of("1", "2", "1000"), jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class));
    }

    @Test
    void seedHasTheVolumesTheBaselineWasMeasuredWith() {
        assertEquals(10, count("SELECT COUNT(*) FROM tipo_produto"));
        assertEquals(2_000, count("SELECT COUNT(*) FROM produto"));
        assertEquals(20_000, count("SELECT COUNT(*) FROM movimento_estoque"));
        assertEquals(10_000, count("SELECT COUNT(*) FROM movimento_estoque WHERE tipo_movimentacao = 'ENTRADA'"));
        assertEquals(10_000, count("SELECT COUNT(*) FROM movimento_estoque WHERE tipo_movimentacao = 'SAIDA'"));
    }

    @Test
    void everyProductTypeHasTwoHundredProductsAndEveryProductTenMovements() {
        assertEquals(List.of(200L), jdbc.queryForList(
                "SELECT DISTINCT COUNT(*) FROM produto GROUP BY tipo_produto_id", Long.class));
        assertEquals(10, count("SELECT COUNT(DISTINCT tipo_produto_id) FROM produto"));
        assertEquals(List.of(10L), jdbc.queryForList(
                "SELECT DISTINCT COUNT(*) FROM movimento_estoque GROUP BY produto_id", Long.class));
        assertEquals(2_000, count("SELECT COUNT(DISTINCT produto_id) FROM movimento_estoque"));
    }

    @Test
    void controlSumsAreFixed() {
        assertEquals(30_000, count(
                "SELECT SUM(quantidade_movimentada) FROM movimento_estoque WHERE tipo_movimentacao = 'SAIDA'"));
        assertEquals(new BigDecimal("3289180.50"), jdbc.queryForObject(
                "SELECT SUM(valor_venda * quantidade_movimentada) FROM movimento_estoque"
                        + " WHERE tipo_movimentacao = 'SAIDA'", BigDecimal.class));
        // O mesmo cálculo do getLucroTotal do relatório, somado sobre todos os produtos
        assertEquals(new BigDecimal("852805.50"), jdbc.queryForObject(
                "SELECT SUM((m.valor_venda - p.valor_fornecedor) * m.quantidade_movimentada)"
                        + " FROM movimento_estoque m JOIN produto p ON p.id = m.produto_id"
                        + " WHERE m.tipo_movimentacao = 'SAIDA'", BigDecimal.class));
        assertEquals(0, count("SELECT COUNT(*) FROM movimento_estoque"
                + " WHERE (tipo_movimentacao = 'ENTRADA') <> (valor_venda IS NULL)"));
    }

    @Test
    void sequencesAreAheadOfTheSeededIds() {
        for (String table : List.of("tipo_produto", "produto", "movimento_estoque")) {
            assertTrue(Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT (SELECT last_value FROM " + table + "_seq) >= (SELECT MAX(id) FROM " + table + ")",
                            Boolean.class)),
                    "sequence behind MAX(id) on " + table);
        }
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? -1 : value;
    }
}
