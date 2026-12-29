package br.com.vortex.authorization;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTestProfile;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;
import java.util.Map;

/**
 * Troca o H2 da suíte por um PostgreSQL de verdade, descartável, com o schema feito pelo Flyway, como fora
 * dos testes. Para o que o H2 não prova: as migrações e as travas de linha.
 *
 * Sem Docker a classe de teste erra; nunca pula em silêncio, nem no CI.
 */
public class PostgresTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
            "quarkus.datasource.db-kind", "postgresql",
            "quarkus.datasource.jdbc.driver", "org.postgresql.Driver",
            "quarkus.hibernate-orm.schema-management.strategy", "none",
            "quarkus.hibernate-orm.sql-load-script", "no-file",
            "quarkus.flyway.migrate-at-start", "true"
        );
    }

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(PostgresResource.class));
    }

    public static class PostgresResource implements QuarkusTestResourceLifecycleManager {

        private PostgreSQLContainer postgres;

        @Override
        public Map<String, String> start() {
            postgres = new PostgreSQLContainer("postgres:18.6-alpine").withDatabaseName("vortex_auth");
            postgres.start();
            return Map.of(
                "quarkus.datasource.jdbc.url", postgres.getJdbcUrl(),
                "quarkus.datasource.username", postgres.getUsername(),
                "quarkus.datasource.password", postgres.getPassword()
            );
        }

        @Override
        public void stop() {
            if (postgres != null) {
                postgres.stop();
            }
        }
    }
}
