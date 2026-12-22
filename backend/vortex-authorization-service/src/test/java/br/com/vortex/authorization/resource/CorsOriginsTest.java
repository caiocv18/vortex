package br.com.vortex.authorization.resource;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;

/**
 * O app de login e o principal chamam o serviço de outra origem, então o navegador pergunta antes (preflight) se pode.
 * O principal troca aqui o refresh token que o login devolve: num endereço fora da lista, a pessoa entra com a senha
 * certa e não chega ao app. Os endereços são os mesmos que o login aceita como retorno (authRedirect.ts).
 *
 * A lista testada é a que vai no jar: o application.properties de teste só ganha nas chaves que repete, e ele não tem
 * nenhuma quarkus.http.cors.*. Copiar a lista para lá faria o teste conferir a cópia.
 */
@QuarkusTest
class CorsOriginsTest {

    /** O login, e o app principal no modo leve e no Vite, no vite preview e no container. */
    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3001", "http://localhost:5173", "http://localhost:4173", "http://localhost:3000"})
    void theLocalAppsMayCallTheService(String origin) {
        preflight(origin).statusCode(200).header("Access-Control-Allow-Origin", is(origin));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example", "http://localhost:30001", "https://localhost:3000"})
    void anyOtherOriginIsRefused(String origin) {
        preflight(origin).statusCode(403).header("Access-Control-Allow-Origin", nullValue());
    }

    private static ValidatableResponse preflight(String origin) {
        return given()
            .header("Origin", origin)
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "content-type")
            .when().options("/api/auth/refresh")
            .then();
    }
}
