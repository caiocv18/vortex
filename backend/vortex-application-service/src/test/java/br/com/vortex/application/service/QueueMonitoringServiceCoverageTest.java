package br.com.vortex.application.service;

import br.com.vortex.application.dto.QueueInfoDTO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Os casos que o {@link QueueMonitoringServiceTest} não cobre: a flag do RabbitMQ ligada sem o bean do
 * RabbitTemplate (o serviço trata como broker ausente), a leitura de zero mensagens e a routing key de teste de
 * cada fila configurada.
 */
class QueueMonitoringServiceCoverageTest {

    private static final String EXCHANGE = "vortex.exchange";
    private static final String FILA = "vortex.auditoria.queue";

    @Test
    void rabbitMqFlagWithoutTheTemplateListsTheMockQueues() {
        List<QueueInfoDTO> filas = rabbitFlagWithoutTemplate().listarFilas();

        assertEquals(2, filas.size());
        assertTrue(filas.stream().allMatch(fila -> "Mock".equals(fila.getTipo())));
        assertEquals("sistema.desenvolvimento.queue", filas.get(0).getNome());
    }

    @Test
    void rabbitMqFlagWithoutTheTemplateAnswersAMockQueueInfo() {
        QueueInfoDTO fila = rabbitFlagWithoutTemplate().obterInformacoesFila(FILA);

        assertEquals(FILA, fila.getNome());
        assertEquals("Mock", fila.getTipo());
        assertEquals("DEVELOPMENT", fila.getStatus());
    }

    @Test
    void kafkaAloneListsOnlyItsTopics() {
        QueueMonitoringService service =
                new QueueMonitoringService(new StaticListableBeanFactory().getBeanProvider(RabbitTemplate.class));
        configure(service, false);
        ReflectionTestUtils.setField(service, "kafkaEnabled", true);

        List<QueueInfoDTO> filas = service.listarFilas();

        assertEquals(5, filas.size());
        assertTrue(filas.stream().allMatch(fila -> "Kafka".equals(fila.getTipo())));
    }

    @Test
    void noBrokerAtAllAnswersAMockQueueInfo() {
        QueueMonitoringService service =
                new QueueMonitoringService(new StaticListableBeanFactory().getBeanProvider(RabbitTemplate.class));
        configure(service, false);

        QueueInfoDTO fila = service.obterInformacoesFila(FILA);

        assertEquals("Mock", fila.getTipo());
        assertEquals("Fila de desenvolvimento (mockada)", fila.getDescricao());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rabbitMqFlagWithoutTheTemplateReportsRabbitMqDisabled() {
        Map<String, Object> status = (Map<String, Object>) rabbitFlagWithoutTemplate().obterStatusSistema();

        assertEquals("DISABLED", status.get("rabbitmqStatus"));
        assertEquals(true, status.get("rabbitmqEnabled"));
    }

    @Test
    void rabbitMqFlagWithoutTheTemplateRefusesToReadMessages() {
        Map<String, Object> resultado = rabbitFlagWithoutTemplate().buscarMensagens(FILA, 5);

        assertEquals("BROKER_DISABLED", resultado.get("status"));
        assertEquals(List.of(), resultado.get("mensagens"));
    }

    @Test
    void rabbitMqFlagWithoutTheTemplateRefusesToPublish() {
        Map<String, Object> resultado = rabbitFlagWithoutTemplate().publicarMensagemTeste(FILA, Map.of("a", 1));

        assertEquals("BROKER_DISABLED", resultado.get("status"));
        assertEquals("RabbitMQ não está habilitado ou disponível", resultado.get("mensagem"));
    }

    @Test
    void readingZeroMessagesNeverTouchesTheQueue() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

        Map<String, Object> resultado = withTemplate(rabbitTemplate).buscarMensagens(FILA, 0);

        assertEquals("QUEUE_EMPTY", resultado.get("status"));
        assertEquals(0, resultado.get("totalEncontradas"));
        verify(rabbitTemplate, never()).receiveAndConvert(anyString(), anyLong());
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "vortex.movimento.estoque.queue, vortex.movimento.estoque.test",
            "vortex.produto.events.queue,    vortex.produto.events.test",
            "vortex.alertas.estoque.queue,   vortex.alertas.estoque.test",
            "vortex.relatorios.events.queue, vortex.relatorios.events.test",
            "vortex.auditoria.queue,         vortex.auditoria.test",
    })
    void eachConfiguredQueuePublishesWithItsTestRoutingKey(String fila, String routingKey) {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

        Map<String, Object> resultado = withTemplate(rabbitTemplate).publicarMensagemTeste(fila, Map.of("a", 1));

        assertEquals("SUCCESS", resultado.get("status"));
        assertEquals(routingKey, resultado.get("routingKey"));
        verify(rabbitTemplate).convertAndSend(eq(EXCHANGE), eq(routingKey), any(Object.class));
        verify(rabbitTemplate, never()).convertAndSend(eq(fila), any(Object.class));
    }

    private static QueueMonitoringService rabbitFlagWithoutTemplate() {
        QueueMonitoringService service =
                new QueueMonitoringService(new StaticListableBeanFactory().getBeanProvider(RabbitTemplate.class));
        return configure(service, true);
    }

    private static QueueMonitoringService withTemplate(RabbitTemplate rabbitTemplate) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("rabbitTemplate", rabbitTemplate);
        return configure(new QueueMonitoringService(beans.getBeanProvider(RabbitTemplate.class)), true);
    }

    private static QueueMonitoringService configure(QueueMonitoringService service, boolean rabbitmqEnabled) {
        ReflectionTestUtils.setField(service, "brokerType", "rabbitmq");
        ReflectionTestUtils.setField(service, "rabbitmqEnabled", rabbitmqEnabled);
        ReflectionTestUtils.setField(service, "kafkaEnabled", false);
        ReflectionTestUtils.setField(service, "exchangeName", EXCHANGE);
        return service;
    }
}
