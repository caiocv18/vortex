package br.com.vortex.application.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestControllerCoverageTest {

    private final TestController controller = new TestController();

    @Test
    void publicEndpointAnswersWithMessageAndTimestamp() {
        long antes = System.currentTimeMillis();
        ResponseEntity<Map<String, String>> response = controller.publicEndpoint();
        long depois = System.currentTimeMillis();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("This is a public endpoint - no auth required", response.getBody().get("message"));
        assertTimestampBetween(antes, depois, response.getBody().get("timestamp"));
    }

    @Test
    void authInfoWithoutHeaderReportsNoHeader() {
        long antes = System.currentTimeMillis();
        ResponseEntity<Map<String, Object>> response = controller.authInfo(null);
        long depois = System.currentTimeMillis();
        Map<String, Object> body = response.getBody();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTimestampBetween(antes, depois, body.get("timestamp"));
        assertEquals(Boolean.FALSE, body.get("hasAuthHeader"));
        assertTrue(body.containsKey("authHeaderValue"));
        assertNull(body.get("authHeaderValue"));
    }

    @Test
    void authInfoKeepsAShortHeaderWhole() {
        Map<String, Object> body = controller.authInfo("Bearer abc").getBody();

        assertEquals(Boolean.TRUE, body.get("hasAuthHeader"));
        assertEquals("Bearer abc...", body.get("authHeaderValue"));
    }

    @Test
    void authInfoCutsALongHeaderAtFiftyCharacters() {
        String header = "Bearer " + "x".repeat(60);

        Map<String, Object> body = controller.authInfo(header).getBody();

        assertEquals(Boolean.TRUE, body.get("hasAuthHeader"));
        assertEquals(header.substring(0, 50) + "...", body.get("authHeaderValue"));
    }

    @Test
    void authInfoKeepsAHeaderOfExactlyFiftyCharactersWhole() {
        String header = "Bearer " + "y".repeat(43);

        Map<String, Object> body = controller.authInfo(header).getBody();

        assertEquals(50, header.length());
        assertEquals(header + "...", body.get("authHeaderValue"));
    }

    private static void assertTimestampBetween(long antes, long depois, Object timestamp) {
        assertNotNull(timestamp);
        long valor = Long.parseLong((String) timestamp);
        assertTrue(valor >= antes && valor <= depois, "timestamp fora da janela da chamada: " + valor);
    }
}
