package br.com.vortex.authorization.service;

import br.com.vortex.authorization.PostgresTestProfile;
import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.util.CapturedLog;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dois cadastros simultâneos com o mesmo e-mail passam os dois pela consulta que recusa repetido, e quem recusa o segundo é o
 * índice único. O PostgreSQL manda o valor junto com o erro ("Key (email)=(...) already exists"), e a exceção sobe até o log.
 */
@QuarkusTest
@TestProfile(PostgresTestProfile.class)
class DuplicateAccountPostgresTest {

    @Inject
    AuthService authService;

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
    @DisplayName("The refusal of a repeated e-mail names the constraint, and not the address")
    void theRefusalDoesNotCarryTheEmail() throws Exception {
        RegisterRequest account = TestDataBuilder.createValidRegisterRequest();

        List<String> lines;
        String refusal;
        try (ExecutorService executor = Executors.newSingleThreadExecutor();
             CapturedLog log = new CapturedLog("");
             Connection other = DriverManager.getConnection(jdbcUrl, username, password);
             PreparedStatement insert = other.prepareStatement("INSERT INTO auth.users (email, username) VALUES (?, ?)")) {
            // O outro cadastro grava primeiro e ainda não fez commit: a consulta deste não o vê, e o índice o faz esperar
            other.setAutoCommit(false);
            insert.setString(1, account.email);
            insert.setString(2, "other-" + account.username);
            insert.executeUpdate();
            Future<?> registration = executor.submit(() -> authService.register(account, "127.0.0.1", "JUnit"));
            await().atMost(Duration.ofSeconds(20)).until(this::waitingForALock, waiting -> waiting == 1);
            other.commit();

            refusal = stackTrace(assertThrows(ExecutionException.class, () -> registration.get(30, TimeUnit.SECONDS)));
            lines = log.lines();
        }

        assertTrue(refusal.contains("users_email_key"), "the refusal must come from the unique index: " + refusal);
        assertFalse(refusal.contains(account.email), refusal);
        assertEquals(List.of(), lines.stream().filter(line -> line.contains(account.email)).toList());
    }

    private static String stackTrace(Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    private int waitingForALock() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
             PreparedStatement query = connection.prepareStatement(
                 "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'");
             ResultSet row = query.executeQuery()) {
            row.next();
            return row.getInt(1);
        }
    }
}
