package br.com.vortex.authorization.service;

import br.com.vortex.authorization.config.MessagingConfig;
import br.com.vortex.authorization.event.AuthEvent;
import br.com.vortex.authorization.event.UserLoggedOutEvent;
import br.com.vortex.authorization.util.CapturedLog;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.transaction.Status;
import jakarta.transaction.TransactionSynchronizationRegistry;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

/**
 * Failure paths of the EventPublisher (no Quarkus): a serialization error, a connector that fails or
 * throws, an interrupted or failed synchronous wait, plus the test-build MockEventPublisher. Error logs
 * are captured through java.util.logging (the JBoss LogManager behind SLF4J in the tests).
 */
class EventPublisherCoverageTest {

    private Emitter<String> emitter;
    private TransactionSynchronizationRegistry registry;
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord logRecord) {
            records.add(logRecord);
        }

        @Override
        public void flush() {
            // Nothing to flush: publish writes straight to the in-memory list
        }

        @Override
        public void close() {
            // Nothing to release
        }
    };
    private final CapturedLog log = new CapturedLog(EventPublisher.class.getPackageName());
    private final Logger publisherLogger = Logger.getLogger(EventPublisher.class.getName());
    private final Logger mockLogger = Logger.getLogger(MockEventPublisher.class.getName());

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        emitter = mock(Emitter.class);
        registry = mock(TransactionSynchronizationRegistry.class);
        when(registry.getTransactionStatus()).thenReturn(Status.STATUS_NO_TRANSACTION);
        handler.setLevel(Level.ALL);
        publisherLogger.addHandler(handler);
        mockLogger.addHandler(handler);
    }

    @AfterEach
    void tearDown() {
        publisherLogger.removeHandler(handler);
        mockLogger.removeHandler(handler);
        log.close();
        // Never leak an interrupt flag into the next test
        Thread.interrupted();
        // Whatever the path of the test, the log names the account by its id: the event also carries the e-mail
        assertEquals(List.of(), log.linesWithAnAddress());
    }

    @Test
    @DisplayName("publishEvent: a serialization failure sends nothing and logs the error")
    void publishEventSkipsWhenSerializationFails() throws JsonProcessingException {
        publisher(failingMapper()).publishEvent(event());

        verifyNoInteractions(emitter);
        verify(registry, never()).getTransactionStatus();
        assertTrue(hasError("Failed to serialize event"), messages());
    }

    @Test
    @DisplayName("publishEventSync: a serialization failure sends nothing and logs the error")
    void publishEventSyncSkipsWhenSerializationFails() throws JsonProcessingException {
        publisher(failingMapper()).publishEventSync(event());

        verifyNoInteractions(emitter);
        verify(registry, never()).getTransactionStatus();
        assertTrue(hasError("Failed to serialize event"), messages());
    }

    @Test
    @DisplayName("publishEvent: a connector that completes exceptionally only logs the failure")
    void asyncFailureIsLogged() {
        when(emitter.send(anyString())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        publisher(new ObjectMapper().findAndRegisterModules()).publishEvent(event());

        verify(emitter).send(anyString());
        LogRecord failure = error("Failed to publish auth event");
        assertNotNull(failure, messages());
        assertEquals("broker down", failure.getThrown().getMessage());
        assertTrue(hasInfo("Published auth event"), messages());
    }

    @Test
    @DisplayName("publishEvent: a connector that completes normally logs no failure")
    void asyncSuccessLogsNoFailure() {
        when(emitter.send(anyString())).thenReturn(CompletableFuture.completedFuture(null));

        publisher(new ObjectMapper().findAndRegisterModules()).publishEvent(event());

        verify(emitter).send(contains("\"eventType\":\"user.logged_out\""));
        assertNull(error("Failed to publish auth event"), messages());
        assertTrue(hasInfo("Published auth event"), messages());
    }

    @Test
    @DisplayName("publishEvent: a connector that throws never propagates to the business flow")
    void sendThatThrowsIsSwallowed() {
        when(emitter.send(anyString())).thenThrow(new IllegalStateException("no downstream"));

        assertDoesNotThrow(() -> publisher(new ObjectMapper().findAndRegisterModules()).publishEvent(event()));

        LogRecord failure = error("Unexpected error processing event:");
        assertNotNull(failure, messages());
        assertEquals("no downstream", failure.getThrown().getMessage());
        assertFalse(hasInfo("Published auth event"), messages());
    }

    @Test
    @DisplayName("publishEventSync: an interrupted wait restores the interrupt flag and logs it")
    void interruptedSyncWaitRestoresTheFlag() {
        when(emitter.send(anyString())).thenReturn(new CompletableFuture<>());
        EventPublisher publisher = publisher(new ObjectMapper().findAndRegisterModules());

        Thread.currentThread().interrupt();
        publisher.publishEventSync(event());

        verify(emitter).send(anyString());
        assertTrue(Thread.interrupted(), "the interrupt flag must be set again after the catch");
        assertTrue(hasError("Interrupted while publishing event"), messages());
        assertFalse(hasInfo("Published auth event synchronously"), messages());
    }

    @Test
    @DisplayName("publishEventSync: a failed acknowledgement is logged, not thrown")
    void failedSyncAcknowledgementIsLogged() {
        when(emitter.send(anyString())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("nack")));

        assertDoesNotThrow(() -> publisher(new ObjectMapper().findAndRegisterModules()).publishEventSync(event()));

        verify(emitter).send(anyString());
        LogRecord failure = error("Unexpected error processing event synchronously");
        assertNotNull(failure, messages());
        assertEquals("nack", failure.getThrown().getCause().getMessage());
        assertFalse(Thread.currentThread().isInterrupted());
        assertFalse(hasInfo("Published auth event synchronously"), messages());
    }

    @Test
    @DisplayName("MockEventPublisher only logs, with no dependency behind it")
    void mockPublisherOnlyLogs() {
        MockEventPublisher mock = new MockEventPublisher();

        mock.publishEvent(event());
        mock.publishEventSync(event());

        assertTrue(hasInfo("Mock: Publishing auth event: "), messages());
        assertTrue(hasInfo("Mock: Publishing auth event synchronously"), messages());
        assertEquals(2, records.size(), messages());
    }

    private ObjectMapper failingMapper() throws JsonProcessingException {
        ObjectMapper mapper = mock(ObjectMapper.class);
        when(mapper.writeValueAsString(any(AuthEvent.class)))
            .thenThrow(new JsonProcessingException("synthetic failure") { });
        return mapper;
    }

    private EventPublisher publisher(ObjectMapper mapper) {
        return new EventPublisher(mapper, new MessagingConfig.MessagingProperties(true, "auth"),
            new UserEventsChannel(emitter), registry);
    }

    private LogRecord error(String prefix) {
        return records.stream()
            .filter(r -> r.getLevel().intValue() >= Level.SEVERE.intValue())
            .filter(r -> String.valueOf(r.getMessage()).startsWith(prefix))
            .findFirst().orElse(null);
    }

    private boolean hasError(String prefix) {
        return error(prefix) != null;
    }

    private boolean hasInfo(String prefix) {
        return records.stream()
            .filter(r -> r.getLevel().equals(Level.INFO))
            .anyMatch(r -> String.valueOf(r.getMessage()).startsWith(prefix));
    }

    private String messages() {
        return records.stream().map(r -> r.getLevel() + " " + r.getMessage()).toList().toString();
    }

    private static UserLoggedOutEvent event() {
        return new UserLoggedOutEvent(UUID.randomUUID(), "user@test.com", "user",
            "session-1", "user_initiated", "127.0.0.1", "JUnit");
    }
}
