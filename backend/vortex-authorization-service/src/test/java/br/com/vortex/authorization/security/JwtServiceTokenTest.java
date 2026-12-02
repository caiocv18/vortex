package br.com.vortex.authorization.security;

import br.com.vortex.authorization.entity.Role;
import br.com.vortex.authorization.entity.User;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.jwt.auth.principal.JWTParser;
import jakarta.inject.Inject;
import jakarta.json.JsonArray;
import jakarta.json.JsonString;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Access tokens signed with the test key (src/test/resources/jwt-test) and read back by the real parser:
 * the roles claim follows the user's roles, and a user whose roles were never loaded gets none.
 */
@QuarkusTest
class JwtServiceTokenTest {

    @Inject
    JwtService jwtService;

    @Inject
    JWTParser jwtParser;

    @Test
    @DisplayName("A user without loaded roles gets an access token with an empty roles claim")
    void accessTokenOfUserWithoutRoles() throws Exception {
        User user = user();
        user.roles = null;

        JsonWebToken jwt = jwtParser.parse(jwtService.generateAccessToken(user));

        assertEquals(user.id.toString(), jwt.getSubject());
        assertEquals(Set.of(), roles(jwt));
    }

    @Test
    @DisplayName("The roles claim carries the names of the user's roles")
    void accessTokenCarriesRoleNames() throws Exception {
        User user = user();
        Role role = new Role();
        role.name = "ADMIN";
        user.roles = Set.of(role);

        JsonWebToken jwt = jwtParser.parse(jwtService.generateAccessToken(user));

        assertEquals(Set.of("ADMIN"), roles(jwt));
    }

    private static User user() {
        User user = TestDataBuilder.createTestUser();
        user.id = UUID.randomUUID();
        return user;
    }

    private static Set<String> roles(JsonWebToken jwt) {
        Object claim = jwt.getClaim("roles");
        if (claim instanceof JsonArray array) {
            return array.getValuesAs(JsonString.class).stream().map(JsonString::getString).collect(Collectors.toSet());
        }
        assertNotNull(claim, "the roles claim is always written, empty or not");
        return ((java.util.Collection<?>) claim).stream().map(Object::toString).collect(Collectors.toSet());
    }
}
