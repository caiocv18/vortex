package br.com.vortex.application.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A V1000 do perfil {@code perf} apaga produtos e movimentos: com um perfil de produção ao lado, o boot tem de parar
 * antes de o Flyway rodar.
 */
class PerfProfileGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {"cloud,postgres,perf", "prd,perf", "prod,perf", "perf,production"})
    void stopsTheBootWhenPerfRunsWithAProductionProfile(String profiles) {
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> check(profiles));

        assertTrue(failure.getMessage().contains("perf profile"), failure.getMessage());
    }

    /** {@code preprod} não é produção: o DeploymentProfiles compara o nome inteiro do perfil. */
    @ParameterizedTest
    @ValueSource(strings = {"dev,leve,postgres,perf", "postgres,perf", "preprod,perf", "cloud,postgres", "dev"})
    void passesOutsideProductionAndWithoutPerf(String profiles) {
        assertDoesNotThrow(() -> check(profiles));
    }

    /** Pelo pós-processador que o método {@code @Bean} entrega, o mesmo que o contexto chama antes dos beans. */
    private static void check(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.split(","));
        PerfProfileGuard.failFastOnPerfProfileInProduction(environment)
                .postProcessBeanFactory(new DefaultListableBeanFactory());
    }
}
