package br.com.vortex.authorization.config;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.Config;

import java.util.List;

/**
 * O papel de quem se cadastra ({@code auth.registration.default-role}, da variável {@code AUTH_DEFAULT_ROLE}), que só
 * pode ser um dos papéis de cadastro público.
 *
 * <p>O cadastro é aberto a qualquer pessoa, então um {@code ADMIN} aqui faria de cada conta nova um administrador.
 * Qualquer valor fora da lista impede a subida, em todos os perfis: o vazio e o erro de digitação também, porque com
 * eles o papel não seria achado e as contas nasceriam sem nenhum. A comparação é exata, como a busca em
 * {@code auth.roles}: {@code viewer} em minúsculas é recusado.
 *
 * <p>O valor é lido pelo {@link Config}, e não por {@code @ConfigProperty}: com a propriedade vazia, o Quarkus pararia
 * antes, com uma mensagem que não diz quais papéis valem.
 */
// @Singleton pelo mesmo motivo do DatasourcePasswordValidator: o bean não tem o construtor vazio do @ApplicationScoped
@Singleton
public class RegistrationRole {

    static final List<String> PUBLIC_ROLES = List.of("VIEWER", "USER");

    private final String name;

    @Inject
    RegistrationRole(Config config) {
        this(config.getOptionalValue("auth.registration.default-role", String.class).orElse(""));
    }

    RegistrationRole(String name) {
        this.name = name;
    }

    void onStart(@Observes StartupEvent event) {
        validate();
    }

    void validate() {
        if (!PUBLIC_ROLES.contains(name)) {
            throw new IllegalStateException("Public sign-up cannot grant the role '" + name
                    + "' (auth.registration.default-role, set by AUTH_DEFAULT_ROLE): use "
                    + String.join(" or ", PUBLIC_ROLES));
        }
    }

    public String name() {
        return name;
    }
}
