package br.com.vortex.authorization.service;

import br.com.vortex.authorization.PostgresTestProfile;
import br.com.vortex.authorization.dto.LoginRequest;
import br.com.vortex.authorization.dto.LoginResponse;
import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Logins simultâneos da mesma conta. Só o PostgreSQL prova: o impasse (deadlock) vinha da trava que o gatilho de
 * auth.users pede, e o H2 da suíte não tem o gatilho nem essas travas.
 */
@QuarkusTest
@TestProfile(PostgresTestProfile.class)
class ConcurrentLoginPostgresTest {

    // Um login por conexão do pool (5 na suíte, como no modo leve)
    private static final int CLIENTS = 5;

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
    @DisplayName("Simultaneous logins of one account all succeed, each with its own session")
    void simultaneousLoginsOfOneAccountAllSucceed() throws Exception {
        RegisterRequest account = TestDataBuilder.createValidRegisterRequest();
        authService.register(account, "127.0.0.1", "JUnit");

        assertEquals(CLIENTS, loginTogether(account).size());
    }

    /**
     * A linha do usuário é a linha de largada. Travada por outra conexão, ela segura cada login na chave estrangeira do
     * refresh token. Solta, todos saem juntos, cada um com a trava leve na mão e o UPDATE do last_login por fazer: a
     * ordem que dava o impasse.
     */
    private Set<String> loginTogether(RegisterRequest account) throws Exception {
        LoginRequest request = TestDataBuilder.createLoginRequest(account.username, account.password);
        try (ExecutorService executor = Executors.newFixedThreadPool(CLIENTS);
             Connection gate = DriverManager.getConnection(jdbcUrl, username, password);
             PreparedStatement lock = gate.prepareStatement("SELECT id FROM auth.users WHERE username = ? FOR UPDATE")) {
            gate.setAutoCommit(false);
            lock.setString(1, account.username);
            lock.execute();
            List<Future<LoginResponse>> logins = IntStream.range(0, CLIENTS)
                .mapToObj(_ -> executor.submit(() -> authService.login(request, "127.0.0.1", "JUnit")))
                .toList();
            await().atMost(Duration.ofSeconds(20)).until(this::waitingForALock, waiting -> waiting == CLIENTS);
            gate.commit();

            Set<String> sessions = new HashSet<>();
            for (Future<LoginResponse> login : logins) {
                sessions.add(login.get(30, TimeUnit.SECONDS).refreshToken);
            }
            return sessions;
        }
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
