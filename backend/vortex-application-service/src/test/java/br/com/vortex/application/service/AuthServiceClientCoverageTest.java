package br.com.vortex.application.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Os ramos do {@link AuthServiceClient} que o {@link AuthServiceClientTest} não percorre: resposta 2xx que não é
 * 200 (vira {@code null}), erro HTTP no userinfo (falha do future) e token conferido sem {@code username}.
 */
class AuthServiceClientCoverageTest {

    private final AtomicInteger status = new AtomicInteger(200);
    private HttpServer server;
    private AuthServiceClient client;
    private final AuthTokenVerifier verifier = mock(AuthTokenVerifier.class);

    @BeforeEach
    void startFakeAuthService() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, status.get(), "{\"valid\":true,\"username\":\"ana\"}");
        });
        server.start();
        client = new AuthServiceClient(RestClient.builder(), verifier,
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopFakeAuthService() {
        client.shutdownExecutor();
        server.stop(0);
    }

    @Test
    void validateTokenReturnsNullForASuccessThatIsNot200() {
        status.set(202);

        assertNull(client.validateToken("abc.def.ghi").join());
    }

    @Test
    void getUserInfoReturnsNullForASuccessThatIsNot200() {
        status.set(202);

        assertNull(client.getUserInfo("abc.def.ghi").join());
    }

    @Test
    void getUserInfoReturnsTheBodyFor200() {
        assertEquals("ana", client.getUserInfo("abc.def.ghi").join().get("username"));
    }

    @Test
    void getUserInfoFailsWhenTheAuthServiceAnswersAnError() {
        status.set(503);
        CompletableFuture<Map<String, Object>> userInfo = client.getUserInfo("abc.def.ghi");

        CompletionException failure = assertThrows(CompletionException.class, userInfo::join);

        assertInstanceOf(RuntimeException.class, failure.getCause());
        assertEquals("Auth service user info failed", failure.getCause().getMessage());
    }

    @Test
    void fallbacksLeaveOutTheUsernameWhenTheTokenHasNone() {
        when(verifier.verify("abc.def.ghi")).thenReturn(Optional.of(
                new AuthTokenVerifier.VerifiedToken("42", null, "ana@vortex.dev", List.of("USER"))));

        Map<String, Object> validation = client
                .validateTokenFallback("abc.def.ghi", new RuntimeException("auth fora")).join();
        Map<String, Object> userInfo = client
                .getUserInfoFallback("abc.def.ghi", new RuntimeException("auth fora")).join();

        Map<String, Object> expectedUserInfo = new LinkedHashMap<>();
        expectedUserInfo.put("email", "ana@vortex.dev");
        expectedUserInfo.put("roles", List.of("USER"));
        expectedUserInfo.put("userId", "42");
        expectedUserInfo.put("source", "local-token-extraction");
        assertEquals(expectedUserInfo, userInfo);
        Map<String, Object> expectedValidation = new LinkedHashMap<>(expectedUserInfo);
        expectedValidation.put("source", "local-validation");
        expectedValidation.put("valid", true);
        assertEquals(expectedValidation, validation);
    }

    private static void respond(HttpExchange exchange, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
