package br.com.vortex.application.config;

import br.com.vortex.application.BackendApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.jpa.repository.query.QueryEnhancerFactories;
import org.springframework.data.jpa.repository.query.QueryEnhancerSelector.DefaultQueryEnhancerSelector;

/**
 * Os repositórios como o Spring Boot os acharia sozinho, com uma escolha a mais: o JSqlParser, que está no projeto para o
 * guard do chat do estoque (ADR 0021), não lê as queries deles. Sem isto o Spring Data troca de leitor só por ele estar
 * no classpath, em qualquer perfil e com o chat desligado: uma atualização feita para o chat mexeria no JPA, e uma
 * query nativa que ele não soubesse ler pararia a subida.
 *
 * <p>Com o {@code @EnableJpaRepositories} escrito, a autoconfiguração do Boot recua, e as chaves
 * {@code spring.data.jpa.repositories.*} deixam de ter efeito.
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaRepositories(basePackageClasses = BackendApplication.class,
        queryEnhancerSelector = JpaRepositoriesConfig.SemJSqlParser.class)
public class JpaRepositoriesConfig {

    private JpaRepositoriesConfig() {
    }

    /** O JPQL continua com o leitor do Hibernate; as nativas, com o do próprio Spring Data. */
    public static class SemJSqlParser extends DefaultQueryEnhancerSelector {

        public SemJSqlParser() {
            super(QueryEnhancerFactories.fallback(), jpql());
        }
    }
}
