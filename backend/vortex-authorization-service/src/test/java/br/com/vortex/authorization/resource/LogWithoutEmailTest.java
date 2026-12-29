package br.com.vortex.authorization.resource;

import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.util.CapturedLog;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.opentelemetry.runtime.tracing.instrumentation.resteasy.AttachExceptionHandler;
import io.quarkus.resteasy.reactive.server.runtime.ResteasyReactiveRecorder;
import io.quarkus.test.common.http.TestHTTPEndpoint;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O log do serviço vai para o Grafana Cloud na demo, então o e-mail de quem usa o sistema não pode passar por ele: quem
 * precisa achar uma conta usa o id dela. O caminho em que o banco recusa um e-mail repetido está no
 * DuplicateAccountPostgresTest, porque a mensagem que o levava ao log é do PostgreSQL.
 *
 * O trace vai para o mesmo lugar, e nele o caminho era a exceção de um corpo malformado.
 */
@QuarkusTest
@TestHTTPEndpoint(AuthResource.class)
class LogWithoutEmailTest {

    // Só o mailer de mentira (test, dev e leve) escreve a mensagem inteira no log, com o destinatário. Com um servidor de
    // e-mail de verdade ele não existe
    private static final String MOCK_MAILER = " quarkus-mailer ";

    @Inject
    EntityManager entityManager;

    @Test
    @DisplayName("No log line of a whole session, password recovery included, carries the e-mail address")
    void theLogCarriesNoEmail() {
        RegisterRequest account = TestDataBuilder.createValidRegisterRequest();
        String unknown = "nobody-" + account.email;
        String newPassword = "Other@Password456";

        List<String> lines;
        try (CapturedLog log = new CapturedLog("")) {
            post("/register", account).statusCode(201);
            post("/register", account).statusCode(400);
            post("/login", TestDataBuilder.createLoginRequest(account.email, "Wrong@Password789")).statusCode(401);
            String token = post("/login", TestDataBuilder.createLoginRequest(account.email, account.password))
                .statusCode(200).extract().path("data.refreshToken");
            post("/logout", TestDataBuilder.createRefreshTokenRequest(token)).statusCode(200);
            post("/forgot-password", TestDataBuilder.createForgotPasswordRequest(unknown)).statusCode(200);
            post("/forgot-password", TestDataBuilder.createForgotPasswordRequest(account.email)).statusCode(200);
            post("/reset-password", TestDataBuilder.createResetPasswordRequest(resetToken(account.email), newPassword))
                .statusCode(200);
            lines = log.lines().stream().filter(line -> !line.contains(MOCK_MAILER)).toList();
        }

        String id = userId(account.email);
        assertTrue(lines.stream().anyMatch(line -> line.contains("Password reset email") && line.contains(id)),
            "without the line of the recovery, with the id of the account, the test proves nothing: " + lines);
        assertEquals(List.of(), lines.stream().filter(line -> line.contains(account.email)).toList());
    }

    @Test
    @DisplayName("Nothing attaches the exception of a request to its trace: the one of a malformed body repeats what it read")
    void theTraceDoesNotGetTheExceptionOfARequest() {
        // Só o SDK ligado mostraria o span, e ele fica desligado nos testes. Quem anexa a exceção é um passo desta cadeia
        assertTrue(Stream.of(ResteasyReactiveRecorder.getCurrentDeployment().getAbortHandlerChain())
            .noneMatch(AttachExceptionHandler.class::isInstance));
    }

    private static ValidatableResponse post(String path, Object body) {
        return given().contentType(ContentType.JSON).body(body).when().post(path).then();
    }

    private String resetToken(String email) {
        return (String) entityManager.createNativeQuery("""
            SELECT t.token FROM auth.password_reset_tokens t JOIN auth.users u ON u.id = t.user_id
            WHERE u.email = :email AND t.used = FALSE
            """).setParameter("email", email).getSingleResult();
    }

    private String userId(String email) {
        return entityManager.createNativeQuery("SELECT CAST(id AS VARCHAR) FROM auth.users WHERE email = :email")
            .setParameter("email", email).getSingleResult().toString();
    }
}
