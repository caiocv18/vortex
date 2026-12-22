package br.com.vortex.application.exception;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Um erro inesperado volta como 500 com o ID do erro. Em produção ({@code prd} ou {@code cloud}) a mensagem é
 * genérica, sem nada da exceção; fora dela o detalhe ajuda a depurar.
 */
class GlobalExceptionHandlerTest {

    private static final String INTERNAL_DETAIL = "coluna senha_hash da tabela usuario";

    @ParameterizedTest
    @ValueSource(strings = {"cloud", "prd"})
    void productionHidesTheInternalMessage(String profile) {
        GlobalExceptionHandler.ErrorDetails body = handle(profile);

        assertNotNull(body.getErrorId());
        assertEquals("Ocorreu um erro interno no servidor. ID do erro: " + body.getErrorId(), body.getMessage());
        assertNull(body.getTechnicalDetails());
    }

    @Test
    void developmentShowsTheInternalMessage() {
        GlobalExceptionHandler.ErrorDetails body = handle("dev");

        assertNotNull(body.getErrorId());
        assertTrue(body.getMessage().contains(INTERNAL_DETAIL), body.getMessage());
        assertEquals("IllegalStateException: " + INTERNAL_DETAIL, body.getTechnicalDetails());
    }

    @Test
    void insufficientStockIsBadRequestStampedInTheBusinessZone() {
        LocalDateTime before = LocalDateTime.now(BusinessTime.ZONE);

        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleEstoqueInsuficienteException(new EstoqueInsuficienteException("sem estoque"), request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("ESTOQUE_INSUFICIENTE", response.getBody().getErrorCode());
        assertStampedSince(before, response.getBody().getTimestamp());
    }

    @Test
    void invalidArgumentListsTheFieldErrors() throws NoSuchMethodException {
        LocalDateTime before = LocalDateTime.now(BusinessTime.ZONE);
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Form(), "form");
        binding.rejectValue("nome", "NotBlank", "nome é obrigatório");
        MethodParameter parameter = new MethodParameter(Form.class.getDeclaredMethod("setNome", String.class), 0);

        ResponseEntity<Object> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleMethodArgumentNotValidException(new MethodArgumentNotValidException(parameter, binding), request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        GlobalExceptionHandler.ValidationErrorDetails body =
                assertInstanceOf(GlobalExceptionHandler.ValidationErrorDetails.class, response.getBody());
        assertEquals(Map.of("nome", "nome é obrigatório"), body.getErrors());
        assertStampedSince(before, body.getTimestamp());
    }

    @Test
    void invalidEnumParameterIsBadRequestListingTheAcceptedValues() throws NoSuchMethodException {
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException("TROCA",
                TipoMovimentacao.class, "tipo", formParameter(), new IllegalArgumentException("TROCA"));

        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleMethodArgumentTypeMismatch(mismatch, request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("INVALID_PARAMETER", response.getBody().getErrorCode());
        assertEquals("Valor inválido para o parâmetro 'tipo'. Valores aceitos: ENTRADA, SAIDA",
                response.getBody().getMessage());
    }

    @Test
    void invalidNumericParameterIsBadRequestWithoutEchoingTheValue() throws NoSuchMethodException {
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException("abc",
                Long.class, "id", formParameter(), new NumberFormatException("abc"));

        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleMethodArgumentTypeMismatch(mismatch, request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("Valor inválido para o parâmetro 'id'", response.getBody().getMessage());
    }

    @Test
    void parameterWithoutARequiredTypeIsBadRequestWithoutAcceptedValues() throws NoSuchMethodException {
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException("x",
                null, "filtro", formParameter(), new IllegalArgumentException("x"));

        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleMethodArgumentTypeMismatch(mismatch, request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("Valor inválido para o parâmetro 'filtro'", response.getBody().getMessage());
    }

    @Test
    void apiMisuseWithoutAnInvalidSortPropertyStaysAnInternalError() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleInvalidSortProperty(new InvalidDataAccessApiUsageException("uso indevido da API"), request());

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("INTERNAL_SERVER_ERROR", response.getBody().getErrorCode());
    }

    @Test
    void pathWithoutHandlerIsNotFound() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleGlobalException(new NoResourceFoundException(HttpMethod.GET, "/api/nao-existe", "api/nao-existe"),
                        request());

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("NOT_FOUND", response.getBody().getErrorCode());
        assertEquals("Recurso não encontrado", response.getBody().getMessage());
        assertNull(response.getBody().getErrorId());
    }

    @Test
    void unsupportedMethodIsMethodNotAllowedWithTheAllowHeader() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleGlobalException(new HttpRequestMethodNotSupportedException("DELETE", List.of("GET")),
                        request());

        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
        assertEquals("GET", response.getHeaders().getFirst(HttpHeaders.ALLOW));
        assertNotNull(response.getBody());
        assertEquals("METHOD_NOT_ALLOWED", response.getBody().getErrorCode());
        assertEquals("Método HTTP não suportado por este recurso", response.getBody().getMessage());
    }

    @Test
    void nonStandardClientStatusWithoutReasonKeepsItsCode() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleGlobalException(new ResponseStatusException(HttpStatusCode.valueOf(499)), request());

        assertEquals(499, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("HTTP_499", response.getBody().getErrorCode());
        assertEquals("Requisição inválida (HTTP 499)", response.getBody().getMessage());
    }

    @Test
    void frameworkServerErrorStaysAnInternalErrorWithItsId() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleGlobalException(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "fila"), request());

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertNotNull(response.getBody().getErrorId());
    }

    /**
     * Só o serviço sabe que uma violação do banco quer dizer "em uso". Um handler para a exceção crua responderia 409
     * também a uma coluna nula ou a um CHECK, que são defeito nosso.
     */
    @Test
    void onlyTheServiceExceptionsAreConflictsAndARawDatabaseViolationStaysAnInternalError() {
        ExceptionHandlerMethodResolver handlers = new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class);

        assertEquals("handleResourceInUseException",
                handlers.resolveMethod(new ResourceInUseException("em uso")).getName());
        assertEquals("handleResourceAlreadyExistsException",
                handlers.resolveMethod(new ResourceAlreadyExistsException("já existe")).getName());
        assertEquals("handleGlobalException",
                handlers.resolveMethod(new DataIntegrityViolationException("coluna nula")).getName());
    }

    @Test
    void unreadableBodyIsBadRequestWithoutTheParserMessage() {
        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(new MockEnvironment())
                .handleHttpMessageNotReadable(new HttpMessageNotReadableException("JSON parse error: br.com.vortex.X",
                        new MockHttpInputMessage(new byte[0])), request());

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("MALFORMED_REQUEST", response.getBody().getErrorCode());
        assertEquals("Corpo da requisição inválido ou ilegível", response.getBody().getMessage());
    }

    private static MethodParameter formParameter() throws NoSuchMethodException {
        return new MethodParameter(Form.class.getDeclaredMethod("setNome", String.class), 0);
    }

    /** Fora do fuso de negócio (o runner roda em UTC) o carimbo cairia 3 h à frente e reprovaria aqui. */
    private static void assertStampedSince(LocalDateTime before, LocalDateTime stamp) {
        assertFalse(stamp.isBefore(before), stamp + " antes de " + before);
        assertFalse(stamp.isAfter(LocalDateTime.now(BusinessTime.ZONE)), stamp + " no futuro");
    }

    private static ServletWebRequest request() {
        return new ServletWebRequest(new MockHttpServletRequest("POST", "/api/movimentos"));
    }

    /** Alvo do binding: o BeanPropertyBindingResult lê a propriedade pelo getter. */
    static class Form {
        private String nome;

        public String getNome() {
            return nome;
        }

        public void setNome(String nome) {
            this.nome = nome;
        }
    }

    private static GlobalExceptionHandler.ErrorDetails handle(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);

        ResponseEntity<GlobalExceptionHandler.ErrorDetails> response = new GlobalExceptionHandler(environment)
                .handleGlobalException(new IllegalStateException(INTERNAL_DETAIL),
                        new ServletWebRequest(new MockHttpServletRequest("GET", "/api/produtos")));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        return response.getBody();
    }
}
