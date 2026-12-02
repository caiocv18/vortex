package br.com.vortex.authorization.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each password rule switched on and off in isolation, without Quarkus: a password that misses exactly one
 * character class passes when that rule is off and fails when it is on, and the requirements text names
 * only the rules that are on.
 */
class PasswordServiceRulesCoverageTest {

    private PasswordService service;

    @BeforeEach
    void setUp() {
        service = new PasswordService();
        service.minLength = 4;
        service.maxLength = 16;
        service.requireUppercase = false;
        service.requireLowercase = false;
        service.requireNumbers = false;
        service.requireSpecialChars = false;
        service.specialChars = "!@#";
    }

    @Test
    void noRulesAcceptsAnyPasswordWithinLength() {
        assertTrue(service.isValidPassword("aaaa"));
        assertFalse(service.isValidPassword("aaa"));
        assertTrue(service.isValidPassword("a".repeat(16)));
        assertFalse(service.isValidPassword("a".repeat(17)));
        assertFalse(service.isValidPassword(null));
    }

    @Test
    void uppercaseRuleDecidesAPasswordWithoutUppercase() {
        assertTrue(service.isValidPassword("abc1!"));
        service.requireUppercase = true;
        assertFalse(service.isValidPassword("abc1!"));
        assertTrue(service.isValidPassword("Abc1!"));
    }

    @Test
    void lowercaseRuleDecidesAPasswordWithoutLowercase() {
        assertTrue(service.isValidPassword("ABC1!"));
        service.requireLowercase = true;
        assertFalse(service.isValidPassword("ABC1!"));
        assertTrue(service.isValidPassword("aBC1!"));
    }

    @Test
    void numbersRuleDecidesAPasswordWithoutDigits() {
        assertTrue(service.isValidPassword("Abcd!"));
        service.requireNumbers = true;
        assertFalse(service.isValidPassword("Abcd!"));
        assertTrue(service.isValidPassword("Abc1!"));
    }

    @Test
    void specialCharsRuleDecidesAPasswordWithoutSpecialChars() {
        assertTrue(service.isValidPassword("Abc12"));
        service.requireSpecialChars = true;
        assertFalse(service.isValidPassword("Abc12"));
        assertTrue(service.isValidPassword("Abc1#"));
    }

    @Test
    void requirementsWithNoRulesMentionOnlyTheLength() {
        assertEquals("Password must be 4-16 characters long", service.getPasswordRequirements());
    }

    @Test
    void requirementsWithEveryRuleMentionEachOne() {
        service.requireUppercase = true;
        service.requireLowercase = true;
        service.requireNumbers = true;
        service.requireSpecialChars = true;

        assertEquals("Password must be 4-16 characters long"
                + ", contain at least one uppercase letter"
                + ", contain at least one lowercase letter"
                + ", contain at least one number"
                + ", contain at least one special character (!@#)",
                service.getPasswordRequirements());
    }
}
