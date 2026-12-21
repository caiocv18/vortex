package br.com.vortex.alerting.evento

import io.awspring.cloud.sqs.listener.AbstractMessageListenerContainer
import io.awspring.cloud.sqs.listener.MessageListenerContainerRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * With the sqs switch the Spring Cloud AWS container reads the configured queue, one message at a time. No AWS:
 * the listeners do not start, and the test credentials are never used.
 */
@SpringBootTest(
    properties = [
        "alerting.sqs.enabled=true",
        "alerting.sqs.fila=fila-de-teste",
        "spring.cloud.aws.sqs.listener.auto-startup=false",
        "spring.cloud.aws.region.static=us-east-1",
        "spring.cloud.aws.credentials.access-key=test-access-key",
        "spring.cloud.aws.credentials.secret-key=test-secret-key",
    ],
)
class SqsWiringTest
    @Autowired
    constructor(
        private val registry: MessageListenerContainerRegistry,
    ) {
        @Test
        fun `um container na fila configurada, com uma mensagem por vez`() {
            val container = registry.listenerContainers.single() as AbstractMessageListenerContainer<*, *, *>

            assertEquals(listOf("fila-de-teste"), container.queueNames.toList())
            assertEquals(1, container.containerOptions.maxConcurrentMessages)
            assertEquals(1, container.containerOptions.maxMessagesPerPoll)
            assertFalse(container.isRunning)
        }
    }
