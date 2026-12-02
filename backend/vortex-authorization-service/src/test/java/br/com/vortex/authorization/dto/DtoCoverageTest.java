package br.com.vortex.authorization.dto;

import br.com.vortex.authorization.config.BusinessTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Plain unit tests for the token validation DTOs and the ApiResponse factories, without Quarkus context.
 */
class DtoCoverageTest {

    @Test
    @DisplayName("ValidateTokenResponse default constructor starts empty and setters store every field")
    void validateTokenResponseSetters() {
        ValidateTokenResponse response = new ValidateTokenResponse();

        assertFalse(response.isValid());
        assertNull(response.getUsername());
        assertNull(response.getEmail());
        assertNull(response.getRoles());
        assertNull(response.getUserId());

        response.setValid(true);
        response.setUsername("synthetic-user");
        response.setEmail("synthetic@example.com");
        response.setRoles(List.of("USER", "ADMIN"));
        response.setUserId("user-id-1");

        assertTrue(response.isValid());
        assertEquals("synthetic-user", response.getUsername());
        assertEquals("synthetic@example.com", response.getEmail());
        assertEquals(List.of("USER", "ADMIN"), response.getRoles());
        assertEquals("user-id-1", response.getUserId());

        response.setValid(false);
        assertFalse(response.isValid());
    }

    @Test
    @DisplayName("ValidateTokenResponse full constructor keeps every argument")
    void validateTokenResponseConstructor() {
        ValidateTokenResponse response = new ValidateTokenResponse(
                true, "synthetic-user", "synthetic@example.com", List.of("VIEWER"), "user-id-2");

        assertTrue(response.isValid());
        assertEquals("synthetic-user", response.getUsername());
        assertEquals("synthetic@example.com", response.getEmail());
        assertEquals(List.of("VIEWER"), response.getRoles());
        assertEquals("user-id-2", response.getUserId());
    }

    @Test
    @DisplayName("ValidateTokenRequest constructors and setter hold the token")
    void validateTokenRequest() {
        ValidateTokenRequest empty = new ValidateTokenRequest();
        assertNull(empty.getToken());

        empty.setToken("synthetic-token");
        assertEquals("synthetic-token", empty.getToken());

        assertEquals("other-token", new ValidateTokenRequest("other-token").getToken());
    }

    @Test
    @DisplayName("ApiResponse.error with data is unsuccessful and carries message, data and timestamp")
    void apiResponseErrorWithData() {
        ApiResponse<List<String>> response = ApiResponse.error("Validation failed", List.of("field"));

        assertFalse(response.success);
        assertEquals("Validation failed", response.message);
        assertEquals(List.of("field"), response.data);
        assertBusinessZone(response);
    }

    @Test
    @DisplayName("ApiResponse.error without data is unsuccessful and has no data")
    void apiResponseErrorWithoutData() {
        ApiResponse<String> response = ApiResponse.error("Denied");

        assertFalse(response.success);
        assertEquals("Denied", response.message);
        assertNull(response.data);
        assertBusinessZone(response);
    }

    @Test
    @DisplayName("ApiResponse.ok factories are successful, with and without data")
    void apiResponseOk() {
        ApiResponse<Integer> withData = ApiResponse.ok("Done", 42);
        assertTrue(withData.success);
        assertEquals("Done", withData.message);
        assertEquals(42, withData.data);
        assertBusinessZone(withData);

        ApiResponse<Integer> withoutData = ApiResponse.ok("Done");
        assertTrue(withoutData.success);
        assertEquals("Done", withoutData.message);
        assertNull(withoutData.data);
        assertBusinessZone(withoutData);
    }

    @Test
    @DisplayName("ApiResponse default constructor stamps the business time zone and leaves the rest empty")
    void apiResponseDefaultConstructor() {
        ApiResponse<Object> response = new ApiResponse<>();

        assertFalse(response.success);
        assertNull(response.message);
        assertNull(response.data);
        assertBusinessZone(response);
    }

    private static void assertBusinessZone(ApiResponse<?> response) {
        assertNotNull(response.timestamp);
        assertEquals(
                BusinessTime.ZONE.getRules().getOffset(response.timestamp.toInstant()),
                response.timestamp.getOffset());
    }
}
