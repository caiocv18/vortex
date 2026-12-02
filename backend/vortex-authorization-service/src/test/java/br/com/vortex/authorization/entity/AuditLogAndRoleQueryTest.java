package br.com.vortex.authorization.entity;

import br.com.vortex.authorization.config.BusinessTime;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Panache statics that need the container: the {@code AuditLog.log} branches (null details, details Jackson
 * cannot serialize, the overload by user id) and the role finders over the roles seeded by the test
 * {@code import.sql}, and {@code PasswordResetToken.consume} (only the first call on a valid token wins).
 * Default test profile, so it shares the boot of the other unprofiled tests.
 */
@QuarkusTest
class AuditLogAndRoleQueryTest {

    private static final String IP = "192.0.2.10";
    private static final String AGENT = "coverage-agent";

    private static AuditLog findOnly(String action) {
        return AuditLog.<AuditLog>find("action", action).singleResult();
    }

    @Test
    @TestTransaction
    void logStoresSerializedDetails() {
        String action = "COVERAGE_DETAILS_" + UUID.randomUUID();

        AuditLog.log((User) null, action, Map.of("key", "value"), IP, AGENT);

        AuditLog stored = findOnly(action);
        assertTrue(stored.details.contains("\"key\""));
        assertTrue(stored.details.contains("\"value\""));
        assertEquals(IP, stored.ipAddress);
        assertEquals(AGENT, stored.userAgent);
        assertNotNull(stored.createdAt);
    }

    @Test
    @TestTransaction
    void logWithoutDetailsStoresNullDetails() {
        String action = "COVERAGE_NULL_DETAILS_" + UUID.randomUUID();

        AuditLog.log((User) null, action, null, IP, AGENT);

        AuditLog stored = findOnly(action);
        assertNull(stored.details);
        assertNull(stored.user);
    }

    @Test
    @TestTransaction
    void logFallsBackToEmptyJsonWhenDetailsCannotBeSerialized() {
        String action = "COVERAGE_BAD_DETAILS_" + UUID.randomUUID();
        // A bare Object has no properties: Jackson refuses it (FAIL_ON_EMPTY_BEANS)
        Map<String, Object> unserializable = Map.of("payload", new Object());

        AuditLog.log((User) null, action, unserializable, IP, AGENT);

        assertEquals("{}", findOnly(action).details);
    }

    @Test
    @TestTransaction
    void logByUserIdResolvesTheUser() {
        User user = new User();
        user.email = "audit-" + UUID.randomUUID() + "@example.com";
        user.username = "audit-" + UUID.randomUUID();
        user.persist();
        String action = "COVERAGE_BY_ID_" + UUID.randomUUID();

        AuditLog.log(user.id, action, null, IP, AGENT);

        AuditLog stored = findOnly(action);
        assertNotNull(stored.user);
        assertEquals(user.id, stored.user.id);
    }

    @Test
    @TestTransaction
    void logByNullUserIdStoresNoUser() {
        String action = "COVERAGE_NULL_ID_" + UUID.randomUUID();

        AuditLog.log((UUID) null, action, null, IP, AGENT);

        assertNull(findOnly(action).user);
    }

    @Test
    @TestTransaction
    void roleFindersReturnTheSeededRoles() {
        Role admin = Role.findAdminRole();
        Role user = Role.findUserRole();

        assertNotNull(admin);
        assertEquals("ADMIN", admin.name);
        assertNotNull(user);
        assertEquals("USER", user.name);
    }

    @Test
    @TestTransaction
    void consumeWinsOnlyOnceAndNeverOnAnExpiredToken() {
        User user = new User();
        user.email = "reset-" + UUID.randomUUID() + "@example.com";
        user.username = "reset-" + UUID.randomUUID();
        user.persist();
        PasswordResetToken valid = resetToken(user, OffsetDateTime.now(BusinessTime.ZONE).plusMinutes(30));
        PasswordResetToken expired = resetToken(user, OffsetDateTime.now(BusinessTime.ZONE).minusMinutes(1));

        assertTrue(PasswordResetToken.consume(valid.id));
        assertFalse(PasswordResetToken.consume(valid.id));
        assertFalse(PasswordResetToken.consume(expired.id));
    }

    private static PasswordResetToken resetToken(User user, OffsetDateTime expiresAt) {
        PasswordResetToken token = new PasswordResetToken();
        token.user = user;
        token.token = "reset-" + UUID.randomUUID();
        token.expiresAt = expiresAt;
        token.persist();
        return token;
    }
}
