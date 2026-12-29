package br.com.vortex.authorization.service;

import br.com.vortex.authorization.dto.*;
import br.com.vortex.authorization.entity.*;
import br.com.vortex.authorization.event.*;
import br.com.vortex.authorization.security.JwtService;
import br.com.vortex.authorization.security.PasswordService;
import br.com.vortex.authorization.util.CapturedLog;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.test.InjectMock;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.NotAuthorizedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Paths of AuthService that AuthServiceTest does not reach: a user without a credential, a refresh
 * token of an inactive user, registration without the USER role, a failing event publisher on every
 * flow and a failing password reset e-mail. Every test rolls back (@TestTransaction).
 */
@QuarkusTest
class AuthServiceCoverageTest {

    private static final String TEST_IP = "127.0.0.1";
    private static final String TEST_USER_AGENT = "Coverage User Agent";
    private static final String ACCESS_TOKEN = "coverage.access.token";
    private static final String REFRESH_TOKEN = "coverage.refresh.token";

    @Inject
    AuthService authService;

    @InjectSpy
    JwtService jwtService;

    @InjectMock
    PasswordService passwordService;

    @InjectMock
    RateLimitService rateLimitService;

    @InjectMock
    EventPublisher eventPublisher;

    @InjectMock
    EmailService emailService;

    @Inject
    EntityManager entityManager;

    private final CapturedLog log = new CapturedLog(AuthService.class.getName());

    @BeforeEach
    void setUp() {
        Mockito.reset(jwtService, passwordService, rateLimitService, eventPublisher, emailService);
        when(rateLimitService.isAllowed(anyString(), anyString())).thenReturn(true);
        when(emailService.sendPasswordResetEmail(anyString(), anyString())).thenReturn(Uni.createFrom().voidItem());
        doReturn(ACCESS_TOKEN).when(jwtService).generateAccessToken(any(User.class));
        doReturn(REFRESH_TOKEN).when(jwtService).generateRefreshToken(any(User.class), any());
        doReturn(3600L).when(jwtService).getAccessTokenExpirationSeconds();
    }

    @AfterEach
    void noLogLineCarriesAnAddress() {
        log.close();
        // Every flow has a failure path that logs, and none of them may name the account by its address
        assertEquals(List.of(), log.linesWithAnAddress());
    }

    @Test
    @DisplayName("Login of an active user without a credential fails and records the attempt")
    @TestTransaction
    void loginWithoutCredentialFails() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        LoginRequest request = TestDataBuilder.createLoginRequest(user.email, "synthetic-pw");

        NotAuthorizedException exception = assertThrows(NotAuthorizedException.class,
            () -> authService.login(request, TEST_IP, TEST_USER_AGENT));

        assertEquals("Invalid credentials", exception.getMessage());
        verify(rateLimitService).recordFailedAttempt(user.email, TEST_IP);
        // Short circuit: with no credential there is no hash to compare against
        verify(passwordService, never()).verifyPassword(anyString(), anyString());
        verify(jwtService, never()).generateAccessToken(any(User.class));
    }

    @Test
    @DisplayName("Login succeeds even when the login event cannot be published")
    @TestTransaction
    void loginSurvivesEventFailure() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        TestDataBuilder.createCredential(user, "synthetic-hash").persist();
        LoginRequest request = TestDataBuilder.createLoginRequest(user.email, "synthetic-pw");
        when(passwordService.verifyPassword("synthetic-pw", "synthetic-hash")).thenReturn(true);
        doThrow(new IllegalStateException("broker down")).when(eventPublisher).publishEvent(any());

        LoginResponse response = authService.login(request, TEST_IP, TEST_USER_AGENT);

        assertEquals(ACCESS_TOKEN, response.accessToken);
        assertEquals(REFRESH_TOKEN, response.refreshToken);
        assertEquals(user.email, response.user.email);
        verify(eventPublisher).publishEvent(any(UserLoggedInEvent.class));
        assertNotNull(RefreshToken.findByToken(REFRESH_TOKEN), "the session is stored despite the event failure");
    }

    @Test
    @DisplayName("Registration without the USER role creates the user with no role")
    @TestTransaction
    void registerWithoutUserRoleLeavesUserWithoutRoles() {
        Role userRole = Role.findUserRole();
        assertNotNull(userRole, "import.sql seeds the USER role");
        // Rolled back at the end of the test: drop the links to the role, then the role itself
        entityManager.createNativeQuery("DELETE FROM auth.user_roles WHERE role_id = :id")
            .setParameter("id", userRole.id).executeUpdate();
        entityManager.createNativeQuery("DELETE FROM auth.roles WHERE id = :id")
            .setParameter("id", userRole.id).executeUpdate();
        entityManager.clear();
        assertNull(Role.findUserRole());

        RegisterRequest request = TestDataBuilder.createValidRegisterRequest();
        request.email = "norole-" + System.nanoTime() + "@example.test";
        request.username = "norole" + (System.nanoTime() % 1_000_000);
        when(passwordService.isValidPassword(request.password)).thenReturn(true);
        when(passwordService.hashPassword(request.password)).thenReturn("synthetic-hash");

        LoginResponse response = authService.register(request, TEST_IP, TEST_USER_AGENT);

        assertNotNull(response.user);
        assertTrue(response.user.roles.isEmpty());
        User stored = User.findByEmail(request.email);
        assertTrue(stored.roles.isEmpty());
    }

    @Test
    @DisplayName("Registration succeeds even when the user created event cannot be published")
    @TestTransaction
    void registerSurvivesEventFailure() {
        RegisterRequest request = TestDataBuilder.createValidRegisterRequest();
        request.email = "evtfail-" + System.nanoTime() + "@example.test";
        request.username = "evtfail" + (System.nanoTime() % 1_000_000);
        when(passwordService.isValidPassword(request.password)).thenReturn(true);
        when(passwordService.hashPassword(request.password)).thenReturn("synthetic-hash");
        doThrow(new IllegalStateException("broker down")).when(eventPublisher).publishEvent(any());

        LoginResponse response = authService.register(request, TEST_IP, TEST_USER_AGENT);

        assertEquals(ACCESS_TOKEN, response.accessToken);
        assertEquals(request.email, response.user.email);
        assertTrue(response.user.roles.contains("USER"));
        verify(eventPublisher).publishEvent(any(UserCreatedEvent.class));
        assertNotNull(User.findByEmail(request.email));
    }

    @Test
    @DisplayName("Refresh with a valid token of an inactive user is refused")
    @TestTransaction
    void refreshOfInactiveUserIsRefused() {
        User user = TestDataBuilder.createInactiveUser();
        user.persist();
        String issuedToken = issueRefreshToken(user);
        TestDataBuilder.createRefreshToken(user, issuedToken).persist();
        var request = TestDataBuilder.createRefreshTokenRequest(issuedToken);

        NotAuthorizedException exception = assertThrows(NotAuthorizedException.class,
            () -> authService.refreshToken(request, TEST_IP, TEST_USER_AGENT));

        assertEquals("User account is not active", exception.getMessage());
        verify(jwtService, never()).generateAccessToken(any(User.class));
    }

    @Test
    @DisplayName("Logout revokes the token even when the logout event cannot be published")
    @TestTransaction
    void logoutSurvivesEventFailure() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        String issuedToken = issueRefreshToken(user);
        RefreshToken token = TestDataBuilder.createRefreshToken(user, issuedToken);
        token.persist();
        doThrow(new IllegalStateException("broker down")).when(eventPublisher).publishEvent(any());

        assertDoesNotThrow(() -> authService.logout(issuedToken, TEST_IP, TEST_USER_AGENT));

        verify(eventPublisher).publishEvent(any(UserLoggedOutEvent.class));
        entityManager.flush();
        entityManager.clear();
        RefreshToken stored = RefreshToken.findById(token.id);
        assertTrue(stored.revoked);
    }

    @Test
    @DisplayName("Forgot password still sends the e-mail when the reset event cannot be published")
    @TestTransaction
    void forgotPasswordSurvivesEventFailure() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        when(passwordService.generateSecureToken(32)).thenReturn("synthetic-reset-token");
        doThrow(new IllegalStateException("broker down")).when(eventPublisher).publishEvent(any());

        authService.forgotPassword(TestDataBuilder.createForgotPasswordRequest(user.email), TEST_IP, TEST_USER_AGENT);

        verify(eventPublisher).publishEvent(any(PasswordResetRequestedEvent.class));
        verify(emailService).sendPasswordResetEmail(user.email, "synthetic-reset-token");
        assertNotNull(PasswordResetToken.find("token", "synthetic-reset-token").firstResult());
    }

    @Test
    @DisplayName("Forgot password swallows a failed e-mail delivery and logs the reason without the address")
    @TestTransaction
    void forgotPasswordSwallowsEmailFailure() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        when(passwordService.generateSecureToken(32)).thenReturn("synthetic-reset-token-2");
        AtomicBoolean subscribed = new AtomicBoolean();
        // O servidor de e-mail repete o destinatário na recusa, e nem sempre com as mesmas maiúsculas
        Uni<Void> failing = Uni.createFrom().<Void>failure(new IllegalStateException(
                "recipient address not accepted: 550 5.1.1 <" + user.email.toUpperCase(Locale.ROOT) + ">: User unknown"))
            .onSubscription().invoke(() -> subscribed.set(true));
        when(emailService.sendPasswordResetEmail(user.email, "synthetic-reset-token-2")).thenReturn(failing);

        assertDoesNotThrow(() -> authService.forgotPassword(
            TestDataBuilder.createForgotPasswordRequest(user.email), TEST_IP, TEST_USER_AGENT));

        assertTrue(subscribed.get(), "the delivery is subscribed, so its failure reaches the error handler");
        assertEquals(List.of("ERROR " + AuthService.class.getName() + " Password reset email to user " + user.id + " failed: "
            + "java.lang.IllegalStateException: recipient address not accepted: 550 5.1.1 <[address]>: User unknown"), log.lines());
        verify(eventPublisher).publishEvent(any(PasswordResetRequestedEvent.class));
        assertNotNull(PasswordResetToken.find("token", "synthetic-reset-token-2").firstResult());
    }

    @Test
    @DisplayName("Reset password changes the hash even when the password changed event cannot be published")
    @TestTransaction
    void resetPasswordSurvivesEventFailure() {
        User user = TestDataBuilder.createTestUser();
        user.persist();
        TestDataBuilder.createCredential(user, "synthetic-old-hash").persist();
        TestDataBuilder.createPasswordResetToken(user, "synthetic-reset-token-3").persist();
        ResetPasswordRequest request = TestDataBuilder.createResetPasswordRequest("synthetic-reset-token-3", "synthetic-new-pw");
        when(passwordService.isValidPassword("synthetic-new-pw")).thenReturn(true);
        when(passwordService.hashPassword("synthetic-new-pw")).thenReturn("synthetic-new-hash");
        doThrow(new IllegalStateException("broker down")).when(eventPublisher).publishEvent(any());

        assertDoesNotThrow(() -> authService.resetPassword(request, TEST_IP, TEST_USER_AGENT));

        verify(eventPublisher).publishEvent(any(PasswordChangedEvent.class));
        entityManager.flush();
        entityManager.clear();
        assertEquals("synthetic-new-hash", Credential.findByUserId(user.id).passwordHash);
    }

    /** A signed refresh token instead of the fixed text that setUp stubs for login and registration. */
    private String issueRefreshToken(User user) {
        OffsetDateTime expiresAt = OffsetDateTime.now().plusDays(7);
        doCallRealMethod().when(jwtService).generateRefreshToken(user, expiresAt);
        return jwtService.generateRefreshToken(user, expiresAt);
    }
}
