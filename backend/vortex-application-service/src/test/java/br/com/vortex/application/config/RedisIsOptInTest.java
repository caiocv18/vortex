package br.com.vortex.application.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.jedis.JedisConnectionFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nada no projeto sobe um Redis, então nenhuma combinação de perfis pode precisar de um. A base já ligou o cache nele, e
 * quem não a sobrescrevia herdava a dependência sem aviso: no {@code prd}, com {@code kafka} e sem perfil nenhum, listar
 * os tipos respondia 500, e gravar um produto também, com a mudança já salva, porque o cache só é limpo depois dela.
 */
class RedisIsOptInTest {

    /**
     * Com os arquivos que vão na imagem e a precedência real do Boot. Sem o {@link CacheConfig} não há
     * {@code @EnableCaching}, e as anotações de cache não fazem nada.
     */
    @ParameterizedTest(name = "perfis: {0}")
    @ValueSource(strings = {"default", "kafka", "dev", "dev,postgres", "dev,leve", "prd", "prd,kafka", "prd,rabbitmq", "prd,sqs",
            "cloud,postgres,sqs"})
    void noProfileNeedsRedis(String profiles) {
        withProfiles(profiles).run(context -> assertThat(context).doesNotHaveBean(CacheConfig.class));
    }

    /** Também prova que o teste de cima não passa só porque o {@link CacheConfig} nunca liga. */
    @Test
    void whoHasRedisTurnsTheCacheOnFromOutside() {
        // Como a variável SPRING_CACHE_TYPE, a propriedade do sistema vence o que os perfis dizem
        withProfiles("prd").withSystemProperties("spring.cache.type=redis")
                .run(context -> assertThat(context).hasSingleBean(CacheConfig.class));
    }

    /** O prazo da biblioteca é de 2 segundos por acesso, e a fila por uma conexão do pool nem prazo tem. */
    @Test
    void aRedisThatDoesNotAnswerIsGivenUpQuickly() {
        withProfiles("prd").withSystemProperties("spring.cache.type=redis").run(context -> {
            JedisConnectionFactory factory = context.getBean(JedisConnectionFactory.class);
            assertThat(factory.getClientConfiguration().getConnectTimeout()).isEqualTo(Duration.ofMillis(500));
            assertThat(factory.getClientConfiguration().getReadTimeout()).isEqualTo(Duration.ofMillis(500));
            assertThat(factory.getPoolConfig().getMaxWaitDuration()).isEqualTo(Duration.ofMillis(500));
        });
    }

    private static ApplicationContextRunner withProfiles(String profiles) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.profiles.active=" + profiles)
                .withUserConfiguration(CacheConfig.class);
    }
}
