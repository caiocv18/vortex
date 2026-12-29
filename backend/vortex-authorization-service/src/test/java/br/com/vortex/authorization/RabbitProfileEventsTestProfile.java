package br.com.vortex.authorization;

import br.com.vortex.authorization.util.MainProperties;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTestProfile;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.util.List;
import java.util.Map;

/**
 * O perfil rabbitmq como o launcher o ativa no auth (start-vortex.sh -m rabbitmq), com um RabbitMQ de verdade, descartável. O
 * conector em memória não serve aqui: ele aceita qualquer atributo do canal, e um nome que o conector do RabbitMQ não conhece é
 * ignorado sem aviso. Foi assim que os eventos saíram com a chave de roteamento vazia.
 *
 * <p>Sem Docker a classe de teste erra; nunca pula em silêncio, nem no CI. "test" vem por último: com vários perfis ativos o
 * último vence, então banco, chaves e demais valores continuam os de teste.
 */
public class RabbitProfileEventsTestProfile implements QuarkusTestProfile {

    private static final String EVENTS_IN_RABBITMQ_PROFILE = "%rabbitmq.auth.event.enabled";

    @Override
    public String getConfigProfile() {
        return "rabbitmq,test";
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(EVENTS_IN_RABBITMQ_PROFILE, MainProperties.get(EVENTS_IN_RABBITMQ_PROFILE));
    }

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(RabbitResource.class));
    }

    public static class RabbitResource implements QuarkusTestResourceLifecycleManager {

        private static final int AMQP_PORT = 5672;
        private static final String USER = "vortex-test";

        private GenericContainer<?> rabbit;

        @Override
        public Map<String, String> start() {
            // A imagem do docker-compose.rabbitmq.yml. O Dependabot só muda a de lá: esta acompanha à mão
            rabbit = new GenericContainer<>("rabbitmq:4.4.1-management-alpine")
                .withEnv("RABBITMQ_DEFAULT_USER", USER)
                .withEnv("RABBITMQ_DEFAULT_PASS", USER)
                .withExposedPorts(AMQP_PORT)
                .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
            rabbit.start();
            // Os nomes das variáveis que as linhas %rabbitmq do principal leem
            return Map.of(
                "RABBITMQ_HOST", rabbit.getHost(),
                "RABBITMQ_PORT", String.valueOf(rabbit.getMappedPort(AMQP_PORT)),
                "RABBITMQ_USERNAME", USER,
                "RABBITMQ_PASSWORD", USER,
                "RABBITMQ_VHOST", "/"
            );
        }

        @Override
        public void stop() {
            if (rabbit != null) {
                rabbit.stop();
            }
        }
    }
}
