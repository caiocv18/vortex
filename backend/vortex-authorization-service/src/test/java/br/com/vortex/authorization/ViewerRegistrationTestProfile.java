package br.com.vortex.authorization;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * A demo pública: quem se cadastra nasce VIEWER. A chave sobrescrita é a própria AUTH_DEFAULT_ROLE, não
 * auth.registration.default-role: assim o teste passa pela mesma expressão do application.properties que o
 * operador usa.
 */
public class ViewerRegistrationTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of("AUTH_DEFAULT_ROLE", "VIEWER");
    }
}
