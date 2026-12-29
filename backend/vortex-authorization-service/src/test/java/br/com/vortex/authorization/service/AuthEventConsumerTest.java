package br.com.vortex.authorization.service;

import br.com.vortex.authorization.event.EmailVerifiedEvent;
import br.com.vortex.authorization.event.PasswordChangedEvent;
import br.com.vortex.authorization.event.PasswordResetRequestedEvent;
import br.com.vortex.authorization.event.UserCreatedEvent;
import br.com.vortex.authorization.event.UserLoggedInEvent;
import br.com.vortex.authorization.event.UserLoggedOutEvent;
import br.com.vortex.authorization.util.CapturedLog;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Teste unitário (sem Quarkus) do AuthEventConsumer: cada eventType vai para o seu handler, que lê o JSON
 * na classe certa; um tipo desconhecido só gera aviso; e nenhuma falha de leitura escapa do consumidor
 * (o canal user-events não pode morrer por um evento ruim). O caminho pelo CDI está no DevConsumerWiringTest.
 * Os logs são lidos por um handler do java.util.logging, como lá (o surefire usa o LogManager do JBoss).
 */
class AuthEventConsumerTest {

    private static final String EMAIL = "consumer@test.invalid";
    private static final UUID USER_ID = UUID.fromString("7d9f3a52-0c1e-4b7a-9a55-3f0c6b1d2e4f");
    private static final String USER = "\"userId\":\"" + USER_ID + "\",\"userEmail\":\"" + EMAIL + "\"";

    private ObjectMapper objectMapper;
    private AuthEventConsumer consumer;
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private CapturedLog log;
    private Logger consumerLogger;
    private Handler handler;

    @BeforeEach
    void setUp() {
        objectMapper = spy(new ObjectMapper());
        consumer = new AuthEventConsumer(objectMapper);
        handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                records.add(logRecord);
            }

            @Override
            public void flush() {
                // Nada a descarregar: publish grava direto na lista em memória
            }

            @Override
            public void close() {
                // Nada a liberar: o handler só guarda registros numa lista do teste
            }
        };
        consumerLogger = Logger.getLogger(AuthEventConsumer.class.getName());
        consumerLogger.addHandler(handler);
        log = new CapturedLog(AuthEventConsumer.class.getName());
    }

    @AfterEach
    void tearDown() {
        consumerLogger.removeHandler(handler);
        log.close();
        // O evento leva o e-mail, e nem a leitura que falha pode levá-lo ao log
        assertEquals(List.of(), log.linesWithAnAddress());
    }

    static Stream<Arguments> knownEvents() {
        return Stream.of(
            Arguments.of("user.created", UserCreatedEvent.class,
                ",\"username\":\"consumer\",\"roles\":[\"USER\"],\"isVerified\":true",
                "User created", "Failed to handle user created event"),
            Arguments.of("user.logged_in", UserLoggedInEvent.class,
                ",\"ipAddress\":\"127.0.0.1\",\"loginMethod\":\"password\",\"sessionId\":\"session-1\"",
                "User logged in", "Failed to handle user logged in event"),
            Arguments.of("user.logged_out", UserLoggedOutEvent.class,
                ",\"logoutReason\":\"user_initiated\"",
                "User logged out", "Failed to handle user logged out event"),
            Arguments.of("password.changed", PasswordChangedEvent.class,
                ",\"changeReason\":\"user_request\"",
                "Password changed for user", "Failed to handle password changed event"),
            Arguments.of("password.reset_requested", PasswordResetRequestedEvent.class,
                ",\"requestMethod\":\"email\"",
                "Password reset requested for user", "Failed to handle password reset requested event"),
            Arguments.of("email.verified", EmailVerifiedEvent.class,
                ",\"verificationMethod\":\"link\"",
                "Email verified for user", "Failed to handle email verified event")
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("knownEvents")
    @DisplayName("Each known event type is read into its own class and logged by its handler")
    void knownEventIsHandledByItsOwnHandler(String eventType, Class<?> eventClass, String extraFields,
                                            String handledPrefix, String failurePrefix) throws Exception {
        String json = "{\"eventType\":\"" + eventType + "\"," + USER + extraFields + "}";

        consumer.handleUserEvent(json);

        verify(objectMapper).readValue(json, eventClass);
        verify(objectMapper, times(1)).readValue(anyString(), any(Class.class));
        LogRecord handled = single(handledPrefix);
        assertEquals(Level.INFO, handled.getLevel());
        assertEquals(USER_ID, handled.getParameters()[0], "o handler precisa registrar o id lido do evento");
        assertTrue(messagesStartingWith(failurePrefix).isEmpty(), "um evento válido não pode gerar erro");
        assertTrue(messagesStartingWith("Unknown event type").isEmpty());
        assertTrue(messagesStartingWith("Failed to process auth event").isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("knownEvents")
    @DisplayName("A handler that cannot read its event logs the error and does not let it escape")
    void handlerFailureIsLoggedAndSwallowed(String eventType, Class<?> eventClass, String extraFields,
                                            String handledPrefix, String failurePrefix) throws Exception {
        // readTree aceita o campo extra; readValue na classe do evento recusa (FAIL_ON_UNKNOWN_PROPERTIES)
        String json = "{\"eventType\":\"" + eventType + "\"," + USER + ",\"notAField\":1}";

        assertDoesNotThrow(() -> consumer.handleUserEvent(json));

        verify(objectMapper).readValue(json, eventClass);
        LogRecord failure = single(failurePrefix);
        assertEquals(Level.SEVERE, failure.getLevel());
        assertNotNull(failure.getThrown(), "o erro precisa ir para o log com a causa");
        assertTrue(messagesStartingWith(handledPrefix).isEmpty(), "o handler não pode seguir depois da falha");
        assertTrue(messagesStartingWith("Failed to process auth event").isEmpty(),
            "a falha do handler fica no handler, sem chegar ao catch externo");
    }

    @Test
    @DisplayName("An unknown event type only logs a warning and reads no event class")
    void unknownEventTypeLogsWarning() throws Exception {
        consumer.handleUserEvent("{\"eventType\":\"user.teleported\"," + USER + "}");

        LogRecord warning = single("Unknown event type");
        assertEquals(Level.WARNING, warning.getLevel());
        assertEquals("user.teleported", warning.getParameters()[0]);
        verify(objectMapper, never()).readValue(anyString(), any(Class.class));
        assertTrue(messagesStartingWith("Failed to process auth event").isEmpty());
    }

    @Test
    @DisplayName("A message that is not JSON is logged as a processing failure and swallowed")
    void invalidJsonIsLoggedAndSwallowed() throws Exception {
        assertDoesNotThrow(() -> consumer.handleUserEvent("not json"));

        LogRecord failure = single("Failed to process auth event");
        assertEquals(Level.SEVERE, failure.getLevel());
        assertInstanceOf(JsonProcessingException.class, failure.getThrown());
        assertTrue(messagesStartingWith("Processing auth event").isEmpty());
        verify(objectMapper, never()).readValue(anyString(), any(Class.class));
    }

    @Test
    @DisplayName("A JSON without eventType is logged as a processing failure and swallowed")
    void missingEventTypeIsLoggedAndSwallowed() throws Exception {
        String json = "{" + USER + "}";

        assertDoesNotThrow(() -> consumer.handleUserEvent(json));

        LogRecord failure = single("Failed to process auth event");
        assertInstanceOf(NullPointerException.class, failure.getThrown());
        verify(objectMapper, never()).readValue(eq(json), any(Class.class));
    }

    private List<String> messagesStartingWith(String prefix) {
        return records.stream()
            .map(r -> String.valueOf(r.getMessage()))
            .filter(m -> m.startsWith(prefix))
            .toList();
    }

    private LogRecord single(String prefix) {
        List<LogRecord> matching = records.stream()
            .filter(r -> String.valueOf(r.getMessage()).startsWith(prefix))
            .toList();
        assertEquals(1, matching.size(), "esperava um registro começando por '" + prefix + "'; vistos: "
            + records.stream().map(LogRecord::getMessage).toList());
        return matching.get(0);
    }
}
