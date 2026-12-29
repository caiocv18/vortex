package br.com.vortex.authorization.resource;

import br.com.vortex.authorization.ViewerRegistrationTestProfile;
import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.entity.Role;
import br.com.vortex.authorization.util.TestDataBuilder;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.http.TestHTTPEndpoint;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cadastro com AUTH_DEFAULT_ROLE=VIEWER, a configuração da demo pública. O papel é conferido nas duas pontas: na
 * resposta do cadastro e no validate-token, que lê o banco e é o que o serviço de aplicação usa para autorizar.
 */
@QuarkusTest
@TestProfile(ViewerRegistrationTestProfile.class)
@TestHTTPEndpoint(AuthResource.class)
class ViewerRegistrationTest {

    @Inject
    EntityManager entityManager;

    /** O import.sql dos testes só semeia USER e ADMIN; fora deles o VIEWER vem da migração V5. */
    @BeforeEach
    void seedTheViewerRole() {
        removeTheViewerRole();
        QuarkusTransaction.requiringNew().run(() -> {
            Role viewer = new Role();
            viewer.name = "VIEWER";
            viewer.persist();
        });
    }

    @Test
    @DisplayName("A new account gets VIEWER and nothing else, in the sign-up answer and in validate-token")
    void aNewAccountIsAViewer() {
        JsonPath account = register();

        assertEquals(List.of("VIEWER"), account.getList("data.user.roles"));
        assertEquals(List.of("VIEWER"), rolesOfTheToken(account));
    }

    @Test
    @DisplayName("Without the VIEWER row the account gets no role: it never falls back to USER")
    void aMissingRoleNeverFallsBackToUser() {
        removeTheViewerRole();

        JsonPath account = register();

        assertEquals(List.of(), account.getList("data.user.roles"));
        assertEquals(List.of(), rolesOfTheToken(account));
    }

    private static JsonPath register() {
        RegisterRequest request = TestDataBuilder.createValidRegisterRequest();
        return given()
            .contentType(ContentType.JSON)
            .body(request)
            .when().post("/register")
            .then().statusCode(201)
            .extract().jsonPath();
    }

    private static List<String> rolesOfTheToken(JsonPath account) {
        return given()
            .contentType(ContentType.JSON)
            .body(TestDataBuilder.createValidateTokenRequest(account.getString("data.accessToken")))
            .when().post("/validate-token")
            .then().statusCode(200).body("valid", is(true))
            .extract().jsonPath().getList("roles");
    }

    private void removeTheViewerRole() {
        QuarkusTransaction.requiringNew().run(() -> {
            entityManager.createNativeQuery("DELETE FROM auth.user_roles WHERE role_id IN "
                + "(SELECT id FROM auth.roles WHERE name = 'VIEWER')").executeUpdate();
            Role.delete("name", "VIEWER");
        });
    }
}
