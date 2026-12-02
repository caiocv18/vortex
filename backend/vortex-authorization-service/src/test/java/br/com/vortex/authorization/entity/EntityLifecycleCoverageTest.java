package br.com.vortex.authorization.entity;

import br.com.vortex.authorization.config.BusinessTime;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lifecycle callbacks and state checks of the entities, built by hand (no Quarkus boot): the
 * {@code @PrePersist} defaults for null fields, the values they keep, and every arm of the validity checks.
 */
class EntityLifecycleCoverageTest {

    private static final OffsetDateTime FIXED = OffsetDateTime.parse("2020-01-02T03:04:05-03:00");

    // RefreshToken

    @Test
    void refreshTokenPrePersistFillsNullRevokedAndCreatedAt() {
        RefreshToken token = new RefreshToken();
        token.revoked = null;

        token.prePersist();

        assertEquals(Boolean.FALSE, token.revoked);
        assertNotNull(token.createdAt);
    }

    @Test
    void refreshTokenPrePersistKeepsValuesAlreadySet() {
        RefreshToken token = new RefreshToken();
        token.revoked = true;
        token.createdAt = FIXED;

        token.prePersist();

        assertEquals(Boolean.TRUE, token.revoked);
        assertSame(FIXED, token.createdAt);
    }

    @Test
    void refreshTokenIsInvalidWhenRevokedEvenBeforeExpiry() {
        RefreshToken token = new RefreshToken();
        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).plusHours(1);

        token.revoke();

        assertEquals(Boolean.TRUE, token.revoked);
        assertFalse(token.isValid());
    }

    @Test
    void refreshTokenIsInvalidWithoutExpiry() {
        RefreshToken token = new RefreshToken();
        token.revoked = false;
        token.expiresAt = null;

        assertFalse(token.isValid());
    }

    @Test
    void refreshTokenWithNullRevokedIsValidUntilExpiry() {
        RefreshToken token = new RefreshToken();
        token.revoked = null;
        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).plusHours(1);

        assertTrue(token.isValid());

        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).minusSeconds(1);
        assertFalse(token.isValid());
    }

    // PasswordResetToken

    @Test
    void passwordResetTokenPrePersistFillsNullUsedAndCreatedAt() {
        PasswordResetToken token = new PasswordResetToken();
        token.used = null;

        token.prePersist();

        assertEquals(Boolean.FALSE, token.used);
        assertNotNull(token.createdAt);
    }

    @Test
    void passwordResetTokenPrePersistKeepsValuesAlreadySet() {
        PasswordResetToken token = new PasswordResetToken();
        token.used = true;
        token.createdAt = FIXED;

        token.prePersist();

        assertEquals(Boolean.TRUE, token.used);
        assertSame(FIXED, token.createdAt);
    }

    @Test
    void passwordResetTokenIsValidOnlyWhenUnusedAndNotExpired() {
        PasswordResetToken token = new PasswordResetToken();
        token.used = false;
        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).plusMinutes(30);
        assertTrue(token.isValid());

        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).minusSeconds(1);
        assertFalse(token.isValid());
    }

    @Test
    void passwordResetTokenIsInvalidOnceUsed() {
        PasswordResetToken token = new PasswordResetToken();
        token.expiresAt = OffsetDateTime.now(BusinessTime.ZONE).plusMinutes(30);

        token.markAsUsed();

        assertEquals(Boolean.TRUE, token.used);
        assertFalse(token.isValid());
    }

    @Test
    void passwordResetTokenIsInvalidWithoutExpiry() {
        PasswordResetToken token = new PasswordResetToken();
        token.used = false;
        token.expiresAt = null;

        assertFalse(token.isValid());
    }

    // AuditLog

    @Test
    void auditLogPrePersistFillsCreatedAtOnlyWhenMissing() {
        AuditLog fresh = new AuditLog();
        fresh.prePersist();
        assertNotNull(fresh.createdAt);

        AuditLog stamped = new AuditLog();
        stamped.createdAt = FIXED;
        stamped.prePersist();
        assertSame(FIXED, stamped.createdAt);
    }

    // User

    @Test
    void userPrePersistFillsEveryNullField() {
        User user = new User();
        user.isActive = null;
        user.isVerified = null;

        user.prePersist();

        assertEquals(Boolean.TRUE, user.isActive);
        assertEquals(Boolean.FALSE, user.isVerified);
        assertNotNull(user.createdAt);
        assertNotNull(user.updatedAt);
    }

    @Test
    void userPrePersistKeepsValuesAlreadySet() {
        User user = new User();
        user.isActive = false;
        user.isVerified = true;
        user.createdAt = FIXED;
        user.updatedAt = FIXED;

        user.prePersist();

        assertEquals(Boolean.FALSE, user.isActive);
        assertEquals(Boolean.TRUE, user.isVerified);
        assertSame(FIXED, user.createdAt);
        assertSame(FIXED, user.updatedAt);
    }

    @Test
    void userPreUpdateMovesUpdatedAt() {
        User user = new User();
        user.updatedAt = FIXED;

        user.preUpdate();

        assertTrue(user.updatedAt.isAfter(FIXED));
    }

    @Test
    void userWithoutRolesHasNoRole() {
        User user = new User();
        user.roles = null;

        assertFalse(user.hasRole("USER"));
    }

    @Test
    void userHasOnlyTheRolesItHolds() {
        Role userRole = new Role();
        userRole.name = "USER";
        Role managerRole = new Role();
        managerRole.name = "MANAGER";
        User user = new User();
        user.roles = new HashSet<>(Set.of(userRole, managerRole));

        assertTrue(user.hasRole("USER"));
        assertTrue(user.hasRole("MANAGER"));
        assertFalse(user.hasRole("ADMIN"));
    }

    @Test
    void userWithEmptyRoleSetHasNoRole() {
        User user = new User();
        user.roles = new HashSet<>();

        assertFalse(user.hasRole("USER"));
    }

    @Test
    void userIsActiveAndVerifiedOnlyWhenBothFlagsAreTrue() {
        User user = new User();

        user.isActive = true;
        user.isVerified = true;
        assertTrue(user.isActiveAndVerified());

        user.isActive = true;
        user.isVerified = false;
        assertFalse(user.isActiveAndVerified());

        user.isActive = false;
        user.isVerified = true;
        assertFalse(user.isActiveAndVerified());

        user.isActive = null;
        user.isVerified = null;
        assertFalse(user.isActiveAndVerified());
    }

    // Role

    @Test
    void rolePrePersistFillsMissingCreatedAt() {
        Role role = new Role();

        role.prePersist();

        assertNotNull(role.createdAt);
    }

    @Test
    void rolePrePersistKeepsCreatedAtAlreadySet() {
        Role role = new Role();
        role.createdAt = FIXED;

        role.prePersist();

        assertSame(FIXED, role.createdAt);
    }

    // LoginAttempt

    @Test
    void loginAttemptPrePersistFillsNullSuccessAndAttemptedAt() {
        LoginAttempt attempt = new LoginAttempt();
        attempt.success = null;

        attempt.prePersist();

        assertEquals(Boolean.FALSE, attempt.success);
        assertNotNull(attempt.attemptedAt);
    }

    @Test
    void loginAttemptPrePersistKeepsValuesAlreadySet() {
        LoginAttempt attempt = new LoginAttempt();
        attempt.success = true;
        attempt.attemptedAt = FIXED;

        attempt.prePersist();

        assertEquals(Boolean.TRUE, attempt.success);
        assertSame(FIXED, attempt.attemptedAt);
    }
}
