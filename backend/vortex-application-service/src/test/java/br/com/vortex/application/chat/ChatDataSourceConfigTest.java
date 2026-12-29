package br.com.vortex.application.chat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Quando o chat liga, com os {@code application*.properties} que vão na imagem. Com ele ligado e o banco no ar, é o
 * {@link ChatSomenteLeituraPostgresIntegrationTest}.
 */
class ChatDataSourceConfigTest {

    private final ApplicationContextRunner contexto = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(ChatDataSourceConfig.class);

    @ParameterizedTest
    @ValueSource(strings = {"", "dev", "postgres", "cloud,postgres,sqs", "prd"})
    void vemDesligadoEmTodoPerfil(String perfis) {
        contexto.withPropertyValues("spring.profiles.active=" + perfis)
                .run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(ChatDataSourceConfig.class));
    }

    /** O H2 e o Oracle não têm as views nem o role: ali a chave não liga nada, nem com a senha. */
    @ParameterizedTest
    @ValueSource(strings = {"", "dev", "prd"})
    void foraDoPostgresAChaveNaoLigaNada(String perfis) {
        contexto.withPropertyValues("spring.profiles.active=" + perfis, "VORTEX_CHAT_ENABLED=true",
                        "VORTEX_CHAT_DB_PASSWORD=" + UUID.randomUUID())
                .run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(ChatDataSourceConfig.class));
    }

    @Test
    void ligadoSemASenhaASubidaParaDizendoAVariavel() {
        contexto.withPropertyValues("spring.profiles.active=postgres", "VORTEX_CHAT_ENABLED=true")
                .run(c -> assertThat(c).getFailure().rootCause().hasMessageContaining("VORTEX_CHAT_DB_PASSWORD"));
    }

    @Test
    void ligadoComASenhaVaziaASubidaPara() {
        contexto.withPropertyValues("spring.profiles.active=postgres", "VORTEX_CHAT_ENABLED=true",
                        "VORTEX_CHAT_DB_PASSWORD=")
                .run(c -> assertThat(c).getFailure().rootCause().hasMessageContaining("VORTEX_CHAT_DB_PASSWORD está vazia"));
    }
}
