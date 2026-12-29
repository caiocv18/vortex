package br.com.vortex.authorization.service;

import br.com.vortex.authorization.RabbitProfileEventsTestProfile;
import br.com.vortex.authorization.dto.RegisterRequest;
import br.com.vortex.authorization.util.TestDataBuilder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.BuiltinExchangeType;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Objects;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * No perfil rabbitmq os eventos saem sem AUTH_EVENT_ENABLED, como no kafka, e com a chave de roteamento da configuração: um
 * consumidor que liga a fila por user.auth.* recebe o cadastro, sem precisar do curinga que aceita tudo.
 */
@QuarkusTest
@TestProfile(RabbitProfileEventsTestProfile.class)
class RabbitProfileUserEventsTest {

    private static final String EXCHANGE = "vortex.user.events";

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "RABBITMQ_HOST")
    String host;

    @Inject
    @ConfigProperty(name = "RABBITMQ_PORT")
    int port;

    @Inject
    @ConfigProperty(name = "RABBITMQ_USERNAME")
    String username;

    @Inject
    @ConfigProperty(name = "RABBITMQ_PASSWORD")
    String password;

    @Test
    @DisplayName("A sign-up in the rabbitmq profile reaches a queue bound by user.auth.*")
    void signUpReachesAQueueBoundByTheRoutingKey() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername(username);
        factory.setPassword(password);
        try (Connection connection = factory.newConnection(); Channel channel = connection.createChannel()) {
            // O serviço só declara a exchange no primeiro evento. Declarada antes, e igual, a fila já recebe esse primeiro
            channel.exchangeDeclare(EXCHANGE, BuiltinExchangeType.TOPIC, true);
            String queue = channel.queueDeclare().getQueue();
            channel.queueBind(queue, EXCHANGE, "user.auth.*");
            RegisterRequest user = TestDataBuilder.createValidRegisterRequest();

            given().contentType(ContentType.JSON).body(user).when().post("/api/auth/register").then().statusCode(201);

            GetResponse message = await().atMost(Duration.ofSeconds(15))
                .until(() -> channel.basicGet(queue, true), Objects::nonNull);
            JsonNode event = objectMapper.readTree(message.getBody());
            assertEquals("user.created", event.get("eventType").asText());
            assertEquals(user.username, event.get("username").asText());
            assertEquals("user.auth.auth", message.getEnvelope().getRoutingKey());
        }
    }
}
