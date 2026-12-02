package br.com.vortex.authorization.exception;

import br.com.vortex.authorization.dto.ApiResponse;
import com.fasterxml.jackson.core.JsonParseException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Plain unit tests for the JAX-RS exception mappers, built by hand.
 */
class ExceptionMappersTest {

    @Test
    @DisplayName("BadRequestExceptionMapper answers 400 with the exception message")
    void badRequestMapper() {
        Response response = new BadRequestExceptionMapper()
                .toResponse(new BadRequestException("Missing body"));

        assertEquals(400, response.getStatus());
        ApiResponse<?> body = assertInstanceOf(ApiResponse.class, response.getEntity());
        assertFalse(body.success);
        assertEquals("Missing body", body.message);
        assertNull(body.data);
    }

    @Test
    @DisplayName("JsonProcessingExceptionMapper answers 400 with a generic message, hiding the parser detail")
    void jsonProcessingMapper() {
        Response response = new JsonProcessingExceptionMapper()
                .toResponse(new JsonParseException(null, "Unexpected character at line 1"));

        assertEquals(400, response.getStatus());
        ApiResponse<?> body = assertInstanceOf(ApiResponse.class, response.getEntity());
        assertFalse(body.success);
        assertEquals("Invalid JSON format", body.message);
        assertNull(body.data);
    }
}
