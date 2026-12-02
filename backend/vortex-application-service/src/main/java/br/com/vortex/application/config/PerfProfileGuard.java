package br.com.vortex.application.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Para o boot quando o perfil {@code perf} está ativo junto de um perfil de produção.
 *
 * <p>O {@code perf} soma {@code db/perf} às locations do Flyway, e a {@code V1000} de lá apaga todo produto e todo
 * movimento antes de semear a carga. O arquivo vai no jar e na imagem publicada, então só um comentário separava um
 * {@code cloud,postgres,perf} digitado por engano do banco da demo. Como no {@link DatasourcePasswordCheck}, a
 * recusa é um pós-processador da fábrica de beans, que roda antes de o Flyway existir; o
 * {@link SecurityConfigurationValidator} chegaria depois da migração.
 *
 * <p>Fora de produção a escolha continua de quem sobe: {@code dev,leve,postgres,perf} é o uso previsto
 * (load/README.md), contra um banco descartável.
 */
@Configuration(proxyBeanMethods = false)
public class PerfProfileGuard {

    static final String PERF = "perf";

    // Só os membros estáticos são usados; ver o construtor do DatasourcePasswordCheck
    private PerfProfileGuard() {
    }

    @Bean
    static BeanFactoryPostProcessor failFastOnPerfProfileInProduction(Environment environment) {
        return beanFactory -> check(environment);
    }

    static void check(Environment environment) {
        if (environment.matchesProfiles(PERF) && DeploymentProfiles.isProduction(environment)) {
            throw new IllegalStateException("The perf profile replaces every product and stock movement with the"
                    + " load test seed and must never run with a production profile (prd, prod, production, cloud)");
        }
    }
}
