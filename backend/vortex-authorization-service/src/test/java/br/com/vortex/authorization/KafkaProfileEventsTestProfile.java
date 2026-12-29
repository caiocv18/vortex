package br.com.vortex.authorization;

import br.com.vortex.authorization.util.MainProperties;
import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * O perfil kafka como o launcher o ativa no auth (start-vortex.sh -m kafka roda com o perfil kafka), com o
 * conector do canal user-events trocado pelo em memória, para não precisar de broker.
 *
 * <p>Na suíte, os dois application.properties são lidos, e o de src/test/resources só vence nas chaves que repete.
 * Ele repete auth.event.enabled=false, que ganha até da linha %kafka do principal, a que liga os eventos no perfil
 * kafka. Por isso essa linha é lida do principal, o mesmo que vai no jar, e repassada por cima sem mexer no valor: o
 * Quarkus resolve o {@code ${AUTH_EVENT_ENABLED:true}} dele. Apagar ou desligar essa linha reprova o teste.
 *
 * <p>"test" vem por último: com vários perfis ativos o último vence, então banco, chaves e demais valores
 * continuam os de teste.
 */
public class KafkaProfileEventsTestProfile implements QuarkusTestProfile {

    public static final String EVENTS_IN_KAFKA_PROFILE = "%kafka.auth.event.enabled";

    @Override
    public String getConfigProfile() {
        return "kafka,test";
    }

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
            // Troca o smallrye-kafka da linha %kafka do principal. O que vem daqui ganha dos dois arquivos, com ou sem
            // o prefixo do perfil
            "%kafka.mp.messaging.outgoing.user-events.connector", "smallrye-in-memory",
            EVENTS_IN_KAFKA_PROFILE, MainProperties.get(EVENTS_IN_KAFKA_PROFILE)
        );
    }
}
