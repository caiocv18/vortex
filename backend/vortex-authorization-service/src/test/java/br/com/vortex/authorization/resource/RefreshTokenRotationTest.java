package br.com.vortex.authorization.resource;

import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.security.JwtService;
import br.com.vortex.authorization.util.TestDataBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agroal.api.AgroalDataSource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.http.TestHTTPEndpoint;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * Rotação do refresh token ponta a ponta, pela API: cada uso troca o token, e um token já trocado que
 * reaparece derruba a sessão inteira (a família). A tolerância é a do application.properties principal
 * (10 s), provada recuando a data da troca no banco, sem esperar. A corrida entre duas renovações está
 * no RefreshTokenPostgresTest, porque o H2 não tem as travas do banco de verdade.
 */
@QuarkusTest
@TestHTTPEndpoint(AuthResource.class)
class RefreshTokenRotationTest {

    private static final String REFUSED = "Invalid or expired refresh token";
    private static final String OF_USER = "user_id = (SELECT id FROM auth.users WHERE email = :email)";

    @Inject
    EntityManager entityManager;

    @Inject
    AgroalDataSource dataSource;

    @InjectSpy
    JwtService jwtService;

    @Test
    @DisplayName("Every refresh answers another token, in the family and with the expiration of the sign-in")
    void everyRefreshRotatesTheToken() throws Exception {
        Session session = register();

        String second = refreshed(session.token());
        String third = refreshed(second);

        assertNotEquals(session.token(), third);
        // A validade é a do login: renovar não estende a sessão, nem no banco nem no exp do token
        assertEquals(List.of(1L), column(session, "SELECT COUNT(DISTINCT expires_at)"));
        assertEquals(expiration(session.token()), expiration(third));
        assertEquals(List.of(1L), column(session, "SELECT COUNT(DISTINCT family_id)"));
    }

    @Test
    @DisplayName("A rotated token that comes back after the tolerance ends the session, the newest token included")
    void reuseAfterTheToleranceRevokesTheFamily() {
        Session session = register();
        Session otherSession = login(session.user());
        String second = refreshed(session.token());
        rotatedAgo(session, Duration.ofSeconds(11));

        refresh(session.token()).statusCode(401).body("message", is(REFUSED));

        // A revogação sobrevive ao 401: a transação da recusa faz commit
        refresh(second).statusCode(401).body("message", is(REFUSED));
        assertEquals(List.of(1L), auditRows(session, "REFRESH_TOKEN_REUSED"));
        // Só a família do token copiado cai; a outra sessão do mesmo usuário segue
        refresh(otherSession.token()).statusCode(200);
    }

    @Test
    @DisplayName("Within the tolerance the rotated token still renews, and both branches stay in one family")
    void reuseWithinTheToleranceRenews() {
        Session session = register();
        String firstTab = refreshed(session.token());
        rotatedAgo(session, Duration.ofSeconds(5));

        String secondTab = refreshed(session.token());

        assertNotEquals(firstTab, secondTab);
        refresh(firstTab).statusCode(200);
        refresh(secondTab).statusCode(200);
        assertEquals(List.of(1L), column(session, "SELECT COUNT(DISTINCT family_id)"));
        assertEquals(List.of(0L), auditRows(session, "REFRESH_TOKEN_REUSED"));
    }

    @Test
    @DisplayName("Logout with a token already rotated by another tab still ends the whole session")
    void logoutRevokesTheFamily() {
        Session session = register();
        String current = refreshed(session.token());

        given()
            .contentType(ContentType.JSON)
            .body(TestDataBuilder.createRefreshTokenRequest(session.token()))
            .when()
            .post("/logout")
            .then()
            .statusCode(200);

        refresh(current).statusCode(401).body("message", is(REFUSED));
    }

    @Test
    @DisplayName("One revoked row is enough to end the family, so a token born during the revocation is refused")
    void tokenOutsideTheRevocationSnapshotIsRefused() {
        Session session = register();
        String second = refreshed(session.token());
        // O UPDATE da revogação não enxerga a linha que outra transação ainda não gravou
        QuarkusTransaction.requiringNew().run(() -> entityManager
            .createNativeQuery("UPDATE auth.refresh_tokens SET revoked = true WHERE rotated_at IS NOT NULL AND " + OF_USER)
            .setParameter("email", session.user().email).executeUpdate());

        refresh(second).statusCode(401).body("message", is(REFUSED));
    }

    @Test
    @DisplayName("A row past its expiration is refused, whatever the token itself says")
    void expiredRowIsRefused() {
        Session session = register();
        // O exp do token segue valendo: quem recusa aqui é a validade gravada no banco
        QuarkusTransaction.requiringNew().run(() -> entityManager
            .createNativeQuery("UPDATE auth.refresh_tokens SET expires_at = :at WHERE " + OF_USER)
            .setParameter("at", OffsetDateTime.now().minusSeconds(1))
            .setParameter("email", session.user().email).executeUpdate());

        refresh(session.token()).statusCode(401).body("message", is(REFUSED));
        // A recusa vem antes da troca: a linha vencida fica como estava
        assertEquals(List.of(0L), column(session, "SELECT COUNT(rotated_at)"));
    }

    @Test
    @DisplayName("The database keeps only the SHA-256 of each token")
    void theTokenIsNeverStoredInClear() throws Exception {
        Session session = register();
        List<String> tokens = List.of(session.token(), refreshed(session.token()));

        List<String> cells = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT * FROM auth.refresh_tokens")) {
            while (rows.next()) {
                for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
                    cells.add(String.valueOf(rows.getObject(i)));
                }
            }
        }

        for (String token : tokens) {
            assertTrue(cells.stream().noneMatch(cell -> cell.contains(token)), "the table holds a token in clear");
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            assertTrue(cells.contains(HexFormat.of().formatHex(digest)), "the table does not hold the token's hash");
        }
    }

    @Test
    @DisplayName("A failure of the service is a 500 without details, and the same token renews afterwards")
    void failureOfTheServiceIsNotARefusal() {
        Session session = register();
        doThrow(new IllegalStateException("Unable to acquire JDBC Connection [pool exhausted]"))
            .doCallRealMethod()
            .when(jwtService).generateAccessToken(any());

        String body = refresh(session.token()).statusCode(500).body("success", is(false)).extract().asString();

        assertFalse(body.contains("JDBC"), "o corpo não pode expor a exceção interna: " + body);
        // O rollback desfez a troca: quem tenta de novo com o mesmo token não é tratado como cópia
        assertEquals(List.of(0L), column(session, "SELECT COUNT(rotated_at)"));
        refresh(session.token()).statusCode(200);
    }

    @Test
    @DisplayName("No log line of a whole session carries a token, at the configured DEBUG level")
    void theLogCarriesNoToken() {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            private final SimpleFormatter formatter = new SimpleFormatter();

            @Override
            public void publish(LogRecord logRecord) {
                lines.add(logRecord.getLevel() + " " + logRecord.getLoggerName() + " " + formatter.format(logRecord));
            }

            @Override
            public void flush() {
                // Nada a descarregar: publish grava direto na lista em memória
            }

            @Override
            public void close() {
                // Nada a liberar: o handler só guarda linhas numa lista do teste
            }
        };
        handler.setLevel(Level.ALL);
        Logger root = Logger.getLogger("");
        root.addHandler(handler);
        List<String> tokens = new ArrayList<>();
        try {
            Session session = register();
            tokens.add(session.token());
            tokens.add(login(session.user()).token());
            String second = refreshed(session.token());
            tokens.add(second);
            tokens.add(refreshed(second));
            // Assinatura quebrada: o motivo da recusa é a linha de DEBUG do fluxo
            tokens.add(second + "x");
            refresh(second + "x").statusCode(401);
            rotatedAgo(session, Duration.ofSeconds(11));
            refresh(session.token()).statusCode(401);
            given()
                .contentType(ContentType.JSON)
                .body(TestDataBuilder.createRefreshTokenRequest(second))
                .when()
                .post("/logout")
                .then()
                .statusCode(200);
        } finally {
            root.removeHandler(handler);
        }

        assertTrue(lines.stream().anyMatch(line -> line.contains("Refresh token validation failed")),
            "sem a linha de DEBUG do serviço o teste não prova nada: " + lines);
        for (String token : tokens) {
            String signature = token.substring(token.lastIndexOf('.') + 1);
            assertTrue(lines.stream().noneMatch(line -> line.contains(signature)), "a token reached the log");
        }
    }

    private record Session(RegisterRequest user, String token) {
    }

    private static Session register() {
        RegisterRequest user = TestDataBuilder.createValidRegisterRequest();
        String token = given()
            .contentType(ContentType.JSON)
            .body(user)
            .when()
            .post("/register")
            .then()
            .statusCode(201)
            .extract().path("data.refreshToken");
        return new Session(user, token);
    }

    private static Session login(RegisterRequest user) {
        String token = given()
            .contentType(ContentType.JSON)
            .body(TestDataBuilder.createLoginRequest(user.email, user.password))
            .when()
            .post("/login")
            .then()
            .statusCode(200)
            .extract().path("data.refreshToken");
        return new Session(user, token);
    }

    private static ValidatableResponse refresh(String token) {
        return given()
            .contentType(ContentType.JSON)
            .body(TestDataBuilder.createRefreshTokenRequest(token))
            .when()
            .post("/refresh")
            .then();
    }

    private static String refreshed(String token) {
        return refresh(token).statusCode(200).body("data.refreshToken", not(token)).extract().path("data.refreshToken");
    }

    // Simula a passagem do tempo: recua a data da troca dos tokens já trocados do usuário
    private void rotatedAgo(Session session, Duration age) {
        QuarkusTransaction.requiringNew().run(() -> entityManager
            .createNativeQuery("UPDATE auth.refresh_tokens SET rotated_at = :at WHERE rotated_at IS NOT NULL AND " + OF_USER)
            .setParameter("at", OffsetDateTime.now().minus(age))
            .setParameter("email", session.user().email)
            .executeUpdate());
    }

    private List<?> column(Session session, String select) {
        return QuarkusTransaction.requiringNew().call(() -> entityManager
            .createNativeQuery(select + " FROM auth.refresh_tokens WHERE " + OF_USER)
            .setParameter("email", session.user().email)
            .getResultList());
    }

    private List<?> auditRows(Session session, String action) {
        return QuarkusTransaction.requiringNew().call(() -> entityManager
            .createNativeQuery("SELECT COUNT(*) FROM auth.audit_logs WHERE action = :action AND " + OF_USER)
            .setParameter("action", action)
            .setParameter("email", session.user().email)
            .getResultList());
    }

    private static long expiration(String token) throws Exception {
        byte[] payload = Base64.getUrlDecoder().decode(token.split("\\.")[1]);
        return new ObjectMapper().readTree(payload).get("exp").asLong();
    }
}
