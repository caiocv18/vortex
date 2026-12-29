package br.com.vortex.authorization.config;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A regra dos papéis aceitos, sem subir o Quarkus: um valor recusado impediria a própria suíte de subir. */
class RegistrationRoleTest {

    private static final Path MAIN_PROPERTIES = Path.of("src", "main", "resources", "application.properties");

    /**
     * O caminho da produção inteiro: a variável de ambiente, a linha do application.properties que vai no jar, o
     * construtor que o Quarkus injeta e a partida, que é quem chama a conferência. O {@link RegistrationRoleWiringTest}
     * confere que o Quarkus avisa a classe da partida. O vazio está na lista porque não pode virar o USER do padrão.
     */
    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "MANAGER", "", "VIEWR"})
    void theServiceDoesNotStartWithARefusedRole(String variable) throws IOException {
        RegistrationRole role = new RegistrationRole(configWith(Map.of("AUTH_DEFAULT_ROLE", variable)));
        StartupEvent startup = new StartupEvent();

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> role.onStart(startup));

        assertTrue(refusal.getMessage().contains("the role '" + variable + "'"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"VIEWER", "USER"})
    void acceptsThePublicRoles(String name) {
        RegistrationRole role = new RegistrationRole(name);

        assertDoesNotThrow(role::validate);
        assertEquals(name, role.name());
    }

    /** ADMIN e MANAGER existem no banco, então sem a recusa o cadastro os daria; os outros não dariam papel nenhum. */
    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "MANAGER", "", " ", "VIEWR", "viewer", " USER", "VIEWER,ADMIN"})
    void refusesAnyOtherValue(String name) {
        RegistrationRole role = new RegistrationRole(name);

        assertThrows(IllegalStateException.class, role::validate);
    }

    @Test
    void theRefusalSaysWhatToFix() {
        RegistrationRole role = new RegistrationRole("ADMIN");

        IllegalStateException refusal = assertThrows(IllegalStateException.class, role::validate);

        assertEquals("Public sign-up cannot grant the role 'ADMIN' (auth.registration.default-role, set by "
                + "AUTH_DEFAULT_ROLE): use VIEWER or USER", refusal.getMessage());
    }

    private static SmallRyeConfig configWith(Map<String, String> environment) throws IOException {
        // Os interceptores padrão são os que expandem ${...}, como no Quarkus
        return new SmallRyeConfigBuilder()
                .addDefaultInterceptors()
                .withSources(new PropertiesConfigSource(MAIN_PROPERTIES.toUri().toURL(), 250))
                .withSources(new PropertiesConfigSource(environment, "environment", 300))
                .build();
    }
}
