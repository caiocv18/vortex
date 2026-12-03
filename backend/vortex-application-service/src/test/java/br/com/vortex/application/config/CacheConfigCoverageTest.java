package br.com.vortex.application.config;

import br.com.vortex.application.dto.TipoProdutoDTO;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.jedis.JedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

/**
 * A conexão do {@link CacheConfig} (senha só quando configurada, sem abrir conexão) e o ramo do validador
 * polimórfico para tipos de {@code java.util}: mapas passam, um {@code java.util} que não é coleção nem mapa não.
 */
class CacheConfigCoverageTest {

    private final RedisSerializer<Object> serializer = CacheConfig.jsonRedisSerializer();

    @Test
    void connectionFactoryUsesTheConfiguredPassword() {
        RedisStandaloneConfiguration configuration = standaloneConfiguration("redis-test-only");

        assertEquals("cache.internal", configuration.getHostName());
        assertEquals(6380, configuration.getPort());
        assertEquals(RedisPassword.of("redis-test-only"), configuration.getPassword());
    }

    @Test
    void connectionFactoryLeavesAnEmptyPasswordUnset() {
        assertEquals(RedisPassword.none(), standaloneConfiguration("").getPassword());
    }

    @Test
    void connectionFactoryLeavesAMissingPasswordUnset() {
        assertEquals(RedisPassword.none(), standaloneConfiguration(null).getPassword());
    }

    @Test
    void roundTripsAJavaUtilMap() {
        Map<String, Object> value = new HashMap<>();
        value.put("tipo", new TipoProdutoDTO(1L, "Livros"));

        Object read = serializer.deserialize(serializer.serialize(value));

        assertInstanceOf(HashMap.class, read);
        assertEquals(value, read);
    }

    @Test
    void rejectsAJavaUtilTypeThatIsNeitherACollectionNorAMap() {
        // java.util.Date passa no prefixo java.util., mas não é coleção nem mapa: fora da lista
        Map<String, Object> value = new HashMap<>();
        value.put("quando", new Date(0));
        byte[] json = serializer.serialize(value);

        assertThrows(SerializationException.class, () -> serializer.deserialize(json));
    }

    @Test
    void cacheManagerGivesEachCacheItsTtlAndThePrefix() {
        CacheConfig config = new CacheConfig();
        ReflectionTestUtils.setField(config, "defaultTtl", 123456L);

        RedisCacheManager manager = (RedisCacheManager) config.cacheManager(mock(RedisConnectionFactory.class));
        // Como o contêiner faria: cria os caches iniciais, sem abrir conexão
        manager.afterPropertiesSet();

        Map<String, RedisCacheConfiguration> configurations = manager.getCacheConfigurations();
        assertEquals(Duration.ofHours(2), ttl(configurations.get("produto-types")));
        assertEquals(Duration.ofMinutes(30), ttl(configurations.get("produtos")));
        assertEquals(Duration.ofMinutes(5), ttl(configurations.get("jwt-validation")));
        assertEquals(Duration.ofMinutes(10), ttl(configurations.get("jwt-claims")));
        assertEquals(Duration.ofMinutes(15), ttl(configurations.get("usuarios")));
        RedisCacheConfiguration produtos = configurations.get("produtos");
        assertEquals("v2:produtos::", produtos.getKeyPrefixFor("produtos"));
        assertFalse(produtos.getAllowCacheNullValues());
        // Um cache fora da lista usa o padrão: o TTL configurado, o prefixo e o serializer JSON
        RedisCache other = (RedisCache) manager.getCache("outro");
        assertEquals(Duration.ofMillis(123456L), ttl(other.getCacheConfiguration()));
        assertEquals("v2:outro::", other.getCacheConfiguration().getKeyPrefixFor("outro"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisTemplateSerializesKeysAsStringsAndValuesAsJson() {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);

        RedisTemplate<String, Object> template = new CacheConfig().redisTemplate(connectionFactory);

        assertSame(connectionFactory, template.getConnectionFactory());
        assertInstanceOf(StringRedisSerializer.class, template.getKeySerializer());
        assertInstanceOf(StringRedisSerializer.class, template.getHashKeySerializer());
        TipoProdutoDTO tipo = new TipoProdutoDTO(2L, "Jogos");
        RedisSerializer<Object> values = (RedisSerializer<Object>) template.getValueSerializer();
        assertEquals(tipo, values.deserialize(values.serialize(tipo)));
        assertInstanceOf(values.getClass(), template.getHashValueSerializer());
    }

    private static Duration ttl(RedisCacheConfiguration configuration) {
        return configuration.getTtlFunction().getTimeToLive("chave", "valor");
    }

    private static RedisStandaloneConfiguration standaloneConfiguration(String password) {
        CacheConfig config = new CacheConfig();
        ReflectionTestUtils.setField(config, "redisHost", "cache.internal");
        ReflectionTestUtils.setField(config, "redisPort", 6380);
        ReflectionTestUtils.setField(config, "redisPassword", password);

        JedisConnectionFactory factory = (JedisConnectionFactory) config.redisConnectionFactory();
        return factory.getStandaloneConfiguration();
    }
}
