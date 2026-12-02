package br.com.vortex.authorization.event;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Plain unit tests of the auth events: the no-argument constructors (used by Jackson) set the event
 * type, and the full constructors fill the details map with the given values or with the defaults
 * when an optional value is null.
 */
class AuthEventsCoverageTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID TOKEN_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final OffsetDateTime AT = OffsetDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.UTC);

    @Test
    @DisplayName("EmailVerifiedEvent: the no-argument constructor sets only the type, id and timestamp")
    void emailVerifiedDefaultConstructor() {
        EmailVerifiedEvent event = new EmailVerifiedEvent();

        assertEquals("email.verified", event.eventType);
        assertNotNull(event.eventId);
        assertNotNull(event.timestamp);
        assertNull(event.userId);
        assertNull(event.details);
    }

    @Test
    @DisplayName("EmailVerifiedEvent: given values go to the fields and the details")
    void emailVerifiedWithValues() {
        EmailVerifiedEvent event = new EmailVerifiedEvent(USER_ID, "user@test.com", "user", "admin_override",
            TOKEN_ID, "127.0.0.1", "JUnit");

        assertEquals("email.verified", event.eventType);
        assertEquals(USER_ID, event.userId);
        assertEquals("user@test.com", event.userEmail);
        assertEquals("user", event.username);
        assertEquals("admin_override", event.verificationMethod);
        assertEquals(TOKEN_ID, event.verificationTokenId);
        assertEquals("127.0.0.1", event.ipAddress);
        assertEquals("JUnit", event.userAgent);
        assertEquals("admin_override", event.details.get("verificationMethod"));
        assertEquals(TOKEN_ID.toString(), event.details.get("verificationTokenId"));
    }

    @Test
    @DisplayName("EmailVerifiedEvent: null method and token fall back to the defaults in the details")
    void emailVerifiedDefaults() {
        EmailVerifiedEvent event = new EmailVerifiedEvent(USER_ID, "user@test.com", "user", null, null,
            "127.0.0.1", "JUnit");

        assertNull(event.verificationMethod);
        assertNull(event.verificationTokenId);
        assertEquals("email_link", event.details.get("verificationMethod"));
        assertEquals("unknown", event.details.get("verificationTokenId"));
    }

    @Test
    @DisplayName("PasswordChangedEvent: the no-argument constructor sets the type")
    void passwordChangedDefaultConstructor() {
        PasswordChangedEvent event = new PasswordChangedEvent();

        assertEquals("password.changed", event.eventType);
        assertNotNull(event.eventId);
        assertNull(event.details);
    }

    @Test
    @DisplayName("PasswordChangedEvent: given reason and method go to the details")
    void passwordChangedWithValues() {
        PasswordChangedEvent event = new PasswordChangedEvent(USER_ID, "user@test.com", "user", "password_reset",
            "reset_token", "127.0.0.1", "JUnit");

        assertEquals("password_reset", event.changeReason);
        assertEquals("reset_token", event.changeMethod);
        assertEquals("password_reset", event.details.get("changeReason"));
        assertEquals("reset_token", event.details.get("changeMethod"));
    }

    @Test
    @DisplayName("PasswordChangedEvent: null reason and method fall back to the defaults")
    void passwordChangedDefaults() {
        PasswordChangedEvent event = new PasswordChangedEvent(USER_ID, "user@test.com", "user", null, null,
            "127.0.0.1", "JUnit");

        assertEquals("user_request", event.details.get("changeReason"));
        assertEquals("manual", event.details.get("changeMethod"));
    }

    @Test
    @DisplayName("UserLoggedInEvent and UserLoggedOutEvent: the no-argument constructors set the type")
    void loginAndLogoutDefaultConstructors() {
        UserLoggedInEvent loggedIn = new UserLoggedInEvent();
        UserLoggedOutEvent loggedOut = new UserLoggedOutEvent();

        assertEquals("user.logged_in", loggedIn.eventType);
        assertNull(loggedIn.details);
        assertEquals("user.logged_out", loggedOut.eventType);
        assertNull(loggedOut.details);
    }

    @Test
    @DisplayName("UserLoggedInEvent: a given session id goes to the details")
    void userLoggedInWithSession() {
        UserLoggedInEvent event = new UserLoggedInEvent(USER_ID, "user@test.com", "user", Set.of("USER", "ADMIN"),
            new LoginSession("password", AT, "session-1"), new RequestOrigin("127.0.0.1", "JUnit"));

        assertEquals("user.logged_in", event.eventType);
        assertEquals("password", event.loginMethod);
        assertEquals(AT, event.lastLogin);
        assertEquals("session-1", event.sessionId);
        assertEquals("127.0.0.1", event.ipAddress);
        assertEquals("JUnit", event.userAgent);
        assertEquals("session-1", event.details.get("sessionId"));
        assertEquals(2, event.details.get("rolesCount"));
        assertEquals("password", event.details.get("loginMethod"));
    }

    @Test
    @DisplayName("UserLoggedInEvent: a null session id becomes 'unknown' in the details")
    void userLoggedInWithoutSession() {
        UserLoggedInEvent event = new UserLoggedInEvent(USER_ID, "user@test.com", "user", Set.of(),
            new LoginSession("password", AT, null), new RequestOrigin("127.0.0.1", "JUnit"));

        assertNull(event.sessionId);
        assertEquals("unknown", event.details.get("sessionId"));
        assertEquals(0, event.details.get("rolesCount"));
    }

    @Test
    @DisplayName("PasswordResetRequestedEvent: the no-argument constructor sets the type")
    void passwordResetRequestedDefaultConstructor() {
        PasswordResetRequestedEvent event = new PasswordResetRequestedEvent();

        assertEquals("password.reset_requested", event.eventType);
        assertNotNull(event.eventId);
        assertNull(event.details);
    }

    @Test
    @DisplayName("PasswordResetRequestedEvent: a given request method goes to the details")
    void passwordResetRequestedWithMethod() {
        PasswordResetRequestedEvent event = new PasswordResetRequestedEvent(USER_ID, "user@test.com", "user",
            TOKEN_ID, AT, "sms", new RequestOrigin("127.0.0.1", "JUnit"));

        assertEquals("sms", event.requestMethod);
        assertEquals("sms", event.details.get("requestMethod"));
        assertEquals(TOKEN_ID.toString(), event.details.get("resetTokenId"));
        assertEquals(AT.toString(), event.details.get("expiresAt"));
    }

    @Test
    @DisplayName("PasswordResetRequestedEvent: a null request method falls back to 'email'")
    void passwordResetRequestedDefaultMethod() {
        PasswordResetRequestedEvent event = new PasswordResetRequestedEvent(USER_ID, "user@test.com", "user",
            TOKEN_ID, AT, null, new RequestOrigin("127.0.0.1", "JUnit"));

        assertNull(event.requestMethod);
        assertEquals("email", event.details.get("requestMethod"));
    }

    @Test
    @DisplayName("UserLoggedOutEvent: given session and reason go to the details")
    void userLoggedOutWithValues() {
        UserLoggedOutEvent event = new UserLoggedOutEvent(USER_ID, "user@test.com", "user", "session-1",
            "token_expired", "127.0.0.1", "JUnit");

        assertEquals("session-1", event.details.get("sessionId"));
        assertEquals("token_expired", event.details.get("logoutReason"));
    }

    @Test
    @DisplayName("UserLoggedOutEvent: null session and reason fall back to the defaults")
    void userLoggedOutDefaults() {
        UserLoggedOutEvent event = new UserLoggedOutEvent(USER_ID, "user@test.com", "user", null, null,
            "127.0.0.1", "JUnit");

        assertNull(event.sessionId);
        assertNull(event.logoutReason);
        assertEquals("unknown", event.details.get("sessionId"));
        assertEquals("user_initiated", event.details.get("logoutReason"));
    }
}
