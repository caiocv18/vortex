package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.jpa.repository.query.DeclaredQuery;
import org.springframework.data.jpa.repository.query.QueryEnhancerFactories;
import org.springframework.data.jpa.repository.query.QueryEnhancerSelector;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactoryBean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O JSqlParser entrou no projeto para o guard do chat do estoque. Só por estar no classpath, ele viraria o leitor de toda
 * query nativa dos repositórios, em qualquer perfil.
 */
@SpringBootTest
class JpaRepositoriesConfigTest {

    @Autowired
    private ConfigurableListableBeanFactory beans;

    @Test
    void asQueriesDosRepositoriosNaoPassamPeloJSqlParser() {
        assertThat(beans.getBeanNamesForType(JpaRepositoryFactoryBean.class)).isNotEmpty().allSatisfy(fabrica -> {
            QueryEnhancerSelector seletor = seletorDe(BeanFactoryUtils.transformedBeanName(fabrica));

            assertThat(seletor.select(DeclaredQuery.nativeQuery("SELECT id FROM produto")))
                    .isSameAs(QueryEnhancerFactories.fallback());
            assertThat(seletor.select(DeclaredQuery.jpqlQuery("SELECT p FROM Produto p")))
                    .isSameAs(QueryEnhancerFactories.hql());
        });
    }

    /** O que a fábrica do repositório usaria: sem um seletor declarado, é o padrão do Spring Data. */
    private QueryEnhancerSelector seletorDe(String repositorio) {
        Object declarado = beans.getMergedBeanDefinition(repositorio).getPropertyValues().get("queryEnhancerSelector");
        return declarado == null ? QueryEnhancerSelector.DEFAULT_SELECTOR
                : (QueryEnhancerSelector) BeanUtils.instantiateClass((Class<?>) declarado);
    }
}
