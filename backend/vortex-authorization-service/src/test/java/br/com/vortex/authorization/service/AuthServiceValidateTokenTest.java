package br.com.vortex.authorization.service;

import br.com.vortex.authorization.config.RegistrationRole;
import br.com.vortex.authorization.dto.ValidateTokenResponse;
import br.com.vortex.authorization.entity.Role;
import br.com.vortex.authorization.entity.User;
import br.com.vortex.authorization.security.JwtService;
import br.com.vortex.authorization.security.PasswordService;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.smallrye.jwt.auth.principal.JWTParser;
import jakarta.json.Json;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests (no Quarkus) for the claim and user checks of AuthService.validateToken. The parser is a
 * mock, so each case hands over exactly the claims it needs (the signature checks live in
 * AuthServiceTest), and the user lookup goes through a static mock of PanacheEntityBase.findById.
 */
class AuthServiceValidateTokenTest {

    private static final String TOKEN = "synthetic.token.value";

    private JWTParser jwtParser;
    private AuthService authService;
    private MockedStatic<PanacheEntityBase> panache;

    @BeforeEach
    void setUp() {
        jwtParser = mock(JWTParser.class);
        authService = new AuthService(mock(JwtService.class), jwtParser, mock(PasswordService.class),
            mock(RateLimitService.class), mock(EventPublisher.class), mock(EmailService.class),
            mock(RegistrationRole.class));
        panache = mockStatic(PanacheEntityBase.class);
    }

    @AfterEach
    void tearDown() {
        panache.close();
    }

    @Test
    @DisplayName("A token without a subject is invalid and never reaches the user lookup")
    void tokenWithoutSubjectIsInvalid() throws Exception {
        JsonWebToken jwt = jwt(null, "someone@example.test", "someone");

        assertInvalid(authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN)));
        panache.verify(() -> PanacheEntityBase.findById(any()), never());
        verify(jwt).getSubject();
    }

    @Test
    @DisplayName("A token with a subject but no email (the refresh token shape) is invalid")
    void tokenWithoutEmailIsInvalid() throws Exception {
        UUID id = UUID.randomUUID();
        jwt(id.toString(), null, "someone");
        panache.when(() -> PanacheEntityBase.findById(id)).thenReturn(activeUserWithRole("USER"));

        assertInvalid(authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN)));
        panache.verify(() -> PanacheEntityBase.findById(any()), never());
    }

    @Test
    @DisplayName("A subject that is not a UUID is invalid instead of failing")
    void subjectThatIsNotAUuidIsInvalid() throws Exception {
        jwt("not-a-uuid", "someone@example.test", "someone");

        assertInvalid(authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN)));
        panache.verify(() -> PanacheEntityBase.findById(any()), never());
    }

    @Test
    @DisplayName("A subject of a user that does not exist is invalid")
    void unknownUserIsInvalid() throws Exception {
        UUID id = UUID.randomUUID();
        jwt(id.toString(), "someone@example.test", "someone");
        panache.when(() -> PanacheEntityBase.findById(id)).thenReturn(null);

        assertInvalid(authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN)));
        panache.verify(() -> PanacheEntityBase.findById(id));
    }

    @Test
    @DisplayName("A subject of an inactive user is invalid")
    void inactiveUserIsInvalid() throws Exception {
        UUID id = UUID.randomUUID();
        jwt(id.toString(), "someone@example.test", "someone");
        User inactive = TestDataBuilder.createInactiveUser();
        panache.when(() -> PanacheEntityBase.findById(id)).thenReturn(inactive);

        assertInvalid(authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN)));
    }

    @Test
    @DisplayName("JSON string claims are unwrapped, not returned with their JSON quotes")
    void jsonStringClaimsAreUnwrapped() throws Exception {
        UUID id = UUID.randomUUID();
        JsonWebToken jwt = mock(JsonWebToken.class);
        when(jwt.getSubject()).thenReturn(id.toString());
        doReturn(Json.createValue("someone@example.test")).when(jwt).getClaim("email");
        doReturn(Json.createValue("someone")).when(jwt).getClaim("username");
        when(jwtParser.parse(TOKEN)).thenReturn(jwt);

        User user = activeUserWithRole("USER");
        panache.when(() -> PanacheEntityBase.findById(id)).thenReturn(user);

        ValidateTokenResponse response = authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN));

        assertTrue(response.isValid());
        assertEquals("someone@example.test", response.getEmail());
        assertEquals("someone", response.getUsername());
        assertEquals(id.toString(), response.getUserId());
        assertEquals(List.of("USER"), response.getRoles());
    }

    @Test
    @DisplayName("A missing username claim is returned as null on a valid token")
    void missingUsernameClaimIsNull() throws Exception {
        UUID id = UUID.randomUUID();
        jwt(id.toString(), "someone@example.test", null);
        panache.when(() -> PanacheEntityBase.findById(id)).thenReturn(activeUserWithRole("ADMIN"));

        ValidateTokenResponse response = authService.validateToken(TestDataBuilder.createValidateTokenRequest(TOKEN));

        assertTrue(response.isValid());
        assertNull(response.getUsername());
        assertEquals("someone@example.test", response.getEmail());
        assertEquals(List.of("ADMIN"), response.getRoles());
    }

    private JsonWebToken jwt(String subject, String email, String username) throws Exception {
        JsonWebToken jwt = mock(JsonWebToken.class);
        when(jwt.getSubject()).thenReturn(subject);
        doReturn(email).when(jwt).getClaim("email");
        doReturn(username).when(jwt).getClaim("username");
        when(jwtParser.parse(TOKEN)).thenReturn(jwt);
        return jwt;
    }

    private static User activeUserWithRole(String roleName) {
        User user = TestDataBuilder.createTestUser();
        Role role = new Role();
        role.name = roleName;
        user.roles = Set.of(role);
        return user;
    }

    private static void assertInvalid(ValidateTokenResponse response) {
        assertFalse(response.isValid());
        assertNull(response.getUsername());
        assertNull(response.getEmail());
        assertNull(response.getUserId());
        assertNull(response.getRoles());
    }
}
