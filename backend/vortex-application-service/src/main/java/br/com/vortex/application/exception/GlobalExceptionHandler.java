package br.com.vortex.application.exception;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.config.DeploymentProfiles;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Handler global para exceções da aplicação.
 */
@ControllerAdvice
@Slf4j
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    /** Mensagens das recusas 4xx do Spring MVC; um status fora daqui leva a genérica com o código. */
    private static final Map<Integer, String> CLIENT_ERROR_MESSAGES = Map.of(
            400, "Requisição inválida",
            404, "Recurso não encontrado",
            405, "Método HTTP não suportado por este recurso",
            406, "Formato de resposta não aceito",
            413, "Requisição grande demais",
            415, "Tipo de conteúdo não suportado");

    private final Environment environment;

    /**
     * Manipula exceções de recurso não encontrado.
     */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ErrorDetails> handleResourceNotFoundException(
            ResourceNotFoundException exception, WebRequest webRequest) {
        
        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                exception.getMessage(),
                webRequest.getDescription(false),
                "RESOURCE_NOT_FOUND");
        
        return new ResponseEntity<>(errorDetails, HttpStatus.NOT_FOUND);
    }

    /**
     * Excluir o que outros registros ainda usam é conflito com o estado atual: responde 409 com o motivo. Só a exceção
     * do serviço chega aqui; uma violação do banco que ninguém traduziu continua sendo um 500 do handler genérico.
     */
    @ExceptionHandler(ResourceInUseException.class)
    public ResponseEntity<ErrorDetails> handleResourceInUseException(
            ResourceInUseException exception, WebRequest webRequest) {

        return conflict(exception, webRequest, "RESOURCE_IN_USE");
    }

    /**
     * Gravar um valor único que outro registro já tem também é conflito: responde 409 e diz qual valor se repetiu.
     */
    @ExceptionHandler(ResourceAlreadyExistsException.class)
    public ResponseEntity<ErrorDetails> handleResourceAlreadyExistsException(
            ResourceAlreadyExistsException exception, WebRequest webRequest) {

        return conflict(exception, webRequest, "RESOURCE_ALREADY_EXISTS");
    }

    /** A chave de idempotência já é de outro pedido, ou de um movimento excluído: responde 409 e diz o que ela gravou. */
    @ExceptionHandler(ChaveIdempotenciaRecusadaException.class)
    public ResponseEntity<ErrorDetails> handleChaveIdempotenciaRecusada(
            ChaveIdempotenciaRecusadaException exception, WebRequest webRequest) {

        return conflict(exception, webRequest, "IDEMPOTENCY_KEY_CONFLICT");
    }

    private static ResponseEntity<ErrorDetails> conflict(
            RuntimeException exception, WebRequest webRequest, String errorCode) {

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                exception.getMessage(),
                webRequest.getDescription(false),
                errorCode);

        return new ResponseEntity<>(errorDetails, HttpStatus.CONFLICT);
    }

    /**
     * Manipula exceções de estoque insuficiente.
     */
    @ExceptionHandler(EstoqueInsuficienteException.class)
    public ResponseEntity<ErrorDetails> handleEstoqueInsuficienteException(
            EstoqueInsuficienteException exception, WebRequest webRequest) {
        
        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                exception.getMessage(),
                webRequest.getDescription(false),
                "ESTOQUE_INSUFICIENTE");
        
        return new ResponseEntity<>(errorDetails, HttpStatus.BAD_REQUEST);
    }

    /** Passar do máximo do saldo é recusa de negócio, como a falta de estoque: responde 400 com a conta. */
    @ExceptionHandler(SaldoAcimaDoMaximoException.class)
    public ResponseEntity<ErrorDetails> handleSaldoAcimaDoMaximo(
            SaldoAcimaDoMaximoException exception, WebRequest webRequest) {

        return badRequest(exception.getMessage(), "SALDO_ACIMA_DO_MAXIMO", webRequest);
    }

    /** Parâmetro de consulta ou cabeçalho recusado, com o motivo que veio na exceção. */
    @ExceptionHandler(ParametroInvalidoException.class)
    public ResponseEntity<ErrorDetails> handleParametroInvalido(
            ParametroInvalidoException exception, WebRequest webRequest) {

        return invalidParameter(exception.getMessage(), webRequest);
    }

    /**
     * Manipula exceções de validação de argumentos.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Object> handleMethodArgumentNotValidException(
            MethodArgumentNotValidException exception, WebRequest webRequest) {
        
        Map<String, String> errors = new HashMap<>();
        exception.getBindingResult().getAllErrors().forEach(error -> {
            String fieldName = ((FieldError) error).getField();
            String errorMessage = error.getDefaultMessage();
            errors.put(fieldName, errorMessage);
        });
        
        ValidationErrorDetails errorDetails = new ValidationErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                "Erro de validação",
                webRequest.getDescription(false),
                "VALIDATION_ERROR",
                errors);
        
        return new ResponseEntity<>(errorDetails, HttpStatus.BAD_REQUEST);
    }

    /**
     * Ordenação por propriedade que a entidade não tem ({@code sort=foo} numa lista paginada) é erro de quem
     * chamou: responde 400, não 500. O Spring Data levanta a {@code PropertyReferenceException} ao montar a
     * consulta, e o repositório pode entregá-la embrulhada numa {@code InvalidDataAccessApiUsageException};
     * essa, sem a referência inválida na cadeia de causas, continua sendo um 500 do handler genérico.
     */
    @ExceptionHandler({PropertyReferenceException.class, InvalidDataAccessApiUsageException.class})
    public ResponseEntity<ErrorDetails> handleInvalidSortProperty(RuntimeException exception, WebRequest webRequest) {
        PropertyReferenceException invalidProperty = propertyReferenceIn(exception);
        if (invalidProperty == null) {
            return handleGlobalException(exception, webRequest);
        }
        return invalidParameter("Parâmetro sort inválido: a propriedade '" + invalidProperty.getPropertyName()
                + "' não existe", webRequest);
    }

    /**
     * Parâmetro de URL que não converte para o tipo do método ({@code tipo=TROCA} numa lista de movimentos,
     * {@code /api/produtos/abc}) é erro de quem chamou: responde 400, não 500. Para enum, a mensagem lista os
     * valores aceitos; o valor recebido não volta na resposta.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorDetails> handleMethodArgumentTypeMismatch(
            MethodArgumentTypeMismatchException exception, WebRequest webRequest) {

        StringBuilder message = new StringBuilder("Valor inválido para o parâmetro '")
                .append(exception.getName()).append('\'');
        Class<?> requiredType = exception.getRequiredType();
        if (requiredType != null && requiredType.isEnum()) {
            message.append(". Valores aceitos: ").append(Arrays.stream(requiredType.getEnumConstants())
                    .map(String::valueOf)
                    .collect(Collectors.joining(", ")));
        }
        return invalidParameter(message.toString(), webRequest);
    }

    private static PropertyReferenceException propertyReferenceIn(Throwable exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof PropertyReferenceException propertyReference) {
                return propertyReference;
            }
        }
        return null;
    }

    /** 400 de parâmetro de consulta inválido, com o código que o front trata igual para todos eles. */
    private static ResponseEntity<ErrorDetails> invalidParameter(String message, WebRequest webRequest) {
        return badRequest(message, "INVALID_PARAMETER", webRequest);
    }

    private static ResponseEntity<ErrorDetails> badRequest(String message, String errorCode, WebRequest webRequest) {
        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                message,
                webRequest.getDescription(false),
                errorCode);

        return new ResponseEntity<>(errorDetails, HttpStatus.BAD_REQUEST);
    }

    /**
     * Corpo JSON que não se lê (sintaxe quebrada, tipo errado num campo) é erro de quem chamou: responde 400, não
     * 500. A mensagem do parser não volta na resposta, porque pode citar classes internas.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorDetails> handleHttpMessageNotReadable(
            HttpMessageNotReadableException exception, WebRequest webRequest) {

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                "Corpo da requisição inválido ou ilegível",
                webRequest.getDescription(false),
                "MALFORMED_REQUEST");

        return new ResponseEntity<>(errorDetails, HttpStatus.BAD_REQUEST);
    }

    /**
     * Devolve ao Spring Security as recusas do {@code @PreAuthorize}. Sem este handler, o genérico abaixo
     * capturaria a {@code AuthorizationDeniedException} e responderia 500 a um papel sem permissão. Relançada
     * a mesma exceção, o Spring MVC desiste dela e o {@code ExceptionTranslationFilter} responde 403 (ou 401,
     * quando não há autenticação).
     */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    public void rethrowSecurityException(RuntimeException exception) {
        throw exception;
    }

    /**
     * Manipula exceções genéricas.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorDetails> handleGlobalException(
            Exception exception, WebRequest webRequest) {

        if (exception instanceof ErrorResponse errorResponse && errorResponse.getStatusCode().is4xxClientError()) {
            return clientErrorFromFramework(errorResponse, webRequest);
        }

        // Generate a unique error ID for tracking
        String errorId = UUID.randomUUID().toString();
        
        // Log the full exception details for debugging
        log.error("Unhandled exception [ID: {}] - URI: {}", 
                errorId, webRequest.getDescription(false), exception);
        
        // Determine if we're in production mode (prd or the public cloud demo)
        boolean isProduction = DeploymentProfiles.isProduction(environment);

        String userMessage;
        String technicalDetails = null;
        
        if (isProduction) {
            // In production, show generic message to avoid information disclosure
            userMessage = "Ocorreu um erro interno no servidor. ID do erro: " + errorId;
        } else {
            // In development, show more details
            userMessage = "Erro interno: " + exception.getMessage();
            technicalDetails = exception.getClass().getSimpleName() + ": " + exception.getMessage();
        }
        
        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                userMessage,
                webRequest.getDescription(false),
                "INTERNAL_SERVER_ERROR",
                errorId,
                technicalDetails);
        
        return new ResponseEntity<>(errorDetails, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /**
     * As exceções do Spring MVC que já sabem o próprio status 4xx ({@code NoResourceFoundException} num caminho
     * sem handler, {@code HttpRequestMethodNotSupportedException}, {@code HttpMediaTypeNotSupportedException},
     * {@code MissingServletRequestParameterException}...) saem com esse status e os cabeçalhos dele ({@code Allow}
     * no 405), e não como 500. O {@code errorCode} é o nome do status e a mensagem é fixa, em português: o
     * detalhe do Spring vem em inglês e repete o caminho pedido. As de status 5xx seguem o caminho do 500.
     */
    private static ResponseEntity<ErrorDetails> clientErrorFromFramework(ErrorResponse errorResponse,
                                                                         WebRequest webRequest) {
        HttpStatusCode status = errorResponse.getStatusCode();
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String errorCode = knownStatus != null ? knownStatus.name() : "HTTP_" + status.value();

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(BusinessTime.ZONE),
                CLIENT_ERROR_MESSAGES.getOrDefault(status.value(), "Requisição inválida (HTTP " + status.value() + ")"),
                webRequest.getDescription(false),
                errorCode);

        return new ResponseEntity<>(errorDetails, errorResponse.getHeaders(), status);
    }

    /**
     * Classe para detalhes de erro.
     */
    @Getter
    public static class ErrorDetails {
        private final LocalDateTime timestamp;
        private final String message;
        private final String details;
        private final String errorCode;
        private final String errorId;
        private final String technicalDetails;

        public ErrorDetails(LocalDateTime timestamp, String message, String details, String errorCode) {
            this(timestamp, message, details, errorCode, null, null);
        }

        public ErrorDetails(LocalDateTime timestamp, String message, String details, String errorCode, 
                           String errorId, String technicalDetails) {
            this.timestamp = timestamp;
            this.message = message;
            this.details = details;
            this.errorCode = errorCode;
            this.errorId = errorId;
            this.technicalDetails = technicalDetails;
        }
    }

    /**
     * Classe para detalhes de erro de validação.
     */
    @Getter
    public static class ValidationErrorDetails extends ErrorDetails {
        private final Map<String, String> errors;

        public ValidationErrorDetails(LocalDateTime timestamp, String message, String details, 
                                     String errorCode, Map<String, String> errors) {
            super(timestamp, message, details, errorCode);
            this.errors = errors;
        }

    }
}
