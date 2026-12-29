package br.com.vortex.authorization.service;

import br.com.vortex.authorization.PostgresTestProfile;
import br.com.vortex.authorization.dto.LoginResponse;
import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.entity.AuditLog;
import br.com.vortex.authorization.entity.RefreshToken;
import br.com.vortex.authorization.security.JwtService;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotAuthorizedException;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;

/**
 * O que só o PostgreSQL prova na rotação do refresh token: a corrida entre renovações do mesmo token e a
 * migração V7 sobre uma tabela com linhas antigas.
 */
@QuarkusTest
@TestProfile(PostgresTestProfile.class)
class RefreshTokenPostgresTest {

    // Quantidade de renovações simultâneas: uma por conexão do pool (5 na suíte, como no modo leve)
    private static final int CLIENTS = 5;

    @Inject
    AuthService authService;

    @InjectSpy
    JwtService jwtService;

    @Inject
    @ConfigProperty(name = "quarkus.datasource.jdbc.url")
    String jdbcUrl;

    @Inject
    @ConfigProperty(name = "quarkus.datasource.username")
    String username;

    @Inject
    @ConfigProperty(name = "quarkus.datasource.password")
    String password;

    @Test
    @DisplayName("Within the tolerance, simultaneous renewals of one token all succeed, in the same family")
    void simultaneousRenewalsStayInTheFamily() throws Exception {
        String token = register().refreshToken;

        List<String> renewed = renewTogether(token);

        assertFalse(renewed.contains(null), "every tab must be renewed");
        assertEquals(CLIENTS, new HashSet<>(renewed).size(), "each tab gets its own token");
        List<RefreshToken> family = family(token);
        assertEquals(CLIENTS + 1, family.size());
        assertTrue(family.stream().noneMatch(row -> row.revoked));
        for (String each : renewed) {
            assertNotNull(refresh(each), "each branch keeps renewing");
        }
    }

    @Test
    @DisplayName("Without tolerance, only one of the simultaneous renewals wins and the reuse ends the family")
    void onlyOneRenewalRotatesTheToken() throws Exception {
        doReturn(Duration.ZERO).when(jwtService).getRefreshTokenReuseTolerance();
        String token = register().refreshToken;

        List<String> winners = renewTogether(token).stream().filter(Objects::nonNull).toList();

        assertEquals(1, winners.size());
        assertNull(refresh(winners.getFirst()), "the reuse revokes the winner's token too");
        List<RefreshToken> family = family(token);
        assertEquals(2, family.size());
        String sessionId = family.getFirst().familyId.toString();
        long audited = QuarkusTransaction.requiringNew().call(() -> AuditLog.<AuditLog>list("action", "REFRESH_TOKEN_REUSED")
            .stream().filter(row -> row.details.contains(sessionId)).count());
        assertTrue(audited >= 1, "the reuse is audited");
    }

    @Test
    @DisplayName("V7 drops the stored tokens and leaves a unique hash and an index on the family")
    void v7RevokesTheOldSessions() throws Exception {
        String database = "v7_" + System.nanoTime();
        execute(jdbcUrl, "CREATE DATABASE " + database);
        String url = jdbcUrl.replace("/vortex_auth", "/" + database);

        migrate(url, "6");
        execute(url, """
            INSERT INTO auth.users (email, username) VALUES ('old@test.com', 'old');
            INSERT INTO auth.refresh_tokens (user_id, token, expires_at, revoked)
            SELECT id, 'old.token.' || n, now() + interval '7 days', n = 3
            FROM auth.users, generate_series(1, 3) n
            """);
        assertEquals(List.of("3"), query(url, "SELECT count(*) FROM auth.refresh_tokens"));

        migrate(url, "7");

        assertEquals(List.of("0"), query(url, "SELECT count(*) FROM auth.refresh_tokens"));
        assertEquals(List.of("1"), query(url, "SELECT count(*) FROM auth.users"));
        assertEquals(
            List.of("created_at YES", "expires_at NO", "family_id NO", "id NO", "revoked YES", "rotated_at YES",
                "token_hash NO", "user_id NO"),
            query(url, """
                SELECT column_name || ' ' || is_nullable FROM information_schema.columns
                WHERE table_schema = 'auth' AND table_name = 'refresh_tokens' ORDER BY column_name
                """));
        assertEquals(
            List.of("CREATE INDEX idx_refresh_tokens_family_id ON auth.refresh_tokens USING btree (family_id)",
                "CREATE INDEX idx_refresh_tokens_user_id ON auth.refresh_tokens USING btree (user_id)",
                "CREATE UNIQUE INDEX refresh_tokens_pkey ON auth.refresh_tokens USING btree (id)",
                "CREATE UNIQUE INDEX refresh_tokens_token_hash_key ON auth.refresh_tokens USING btree (token_hash)"),
            query(url, """
                SELECT indexdef FROM pg_indexes
                WHERE schemaname = 'auth' AND tablename = 'refresh_tokens' ORDER BY indexname
                """));
    }

    private LoginResponse register() {
        RegisterRequest request = TestDataBuilder.createValidRegisterRequest();
        return authService.register(request, "127.0.0.1", "JUnit");
    }

    /** O token novo, ou null quando a renovação foi recusada. */
    private String refresh(String token) {
        try {
            return authService.refreshToken(TestDataBuilder.createRefreshTokenRequest(token), "127.0.0.1", "JUnit")
                .refreshToken;
        } catch (NotAuthorizedException _) {
            return null;
        }
    }

    private List<String> renewTogether(String token) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(CLIENTS);
        CyclicBarrier start = new CyclicBarrier(CLIENTS);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < CLIENTS; i++) {
                results.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return refresh(token);
                }));
            }
            List<String> renewed = new ArrayList<>();
            for (Future<String> result : results) {
                renewed.add(result.get(30, TimeUnit.SECONDS));
            }
            return renewed;
        } finally {
            executor.shutdownNow();
        }
    }

    private static List<RefreshToken> family(String token) {
        return QuarkusTransaction.requiringNew().call(() ->
            RefreshToken.<RefreshToken>list("familyId", RefreshToken.findByToken(token).familyId));
    }

    private void migrate(String url, String target) {
        Flyway.configure()
            .dataSource(url, username, password)
            .schemas("auth")
            .locations("classpath:db/migration")
            .target(target)
            .load()
            .migrate();
    }

    private void execute(String url, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, username, password);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> query(String url, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, username, password);
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            List<String> values = new ArrayList<>();
            while (rows.next()) {
                values.add(rows.getString(1));
            }
            return values;
        }
    }
}
