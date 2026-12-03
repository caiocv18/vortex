package br.com.vortex.application.controller;

import br.com.vortex.application.dto.QueueInfoDTO;
import br.com.vortex.application.service.QueueMonitoringService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.when;

/**
 * Respostas do {@link QueueController} chamado direto, com o serviço simulado: o caminho feliz de cada rota, o 404
 * de fila inexistente e o 500 sem corpo quando o serviço falha. A autorização ({@code @AdminOnly}) fica no
 * {@code EndpointAuthorizationCoverageTest}.
 */
@ExtendWith(MockitoExtension.class)
class QueueControllerCoverageTest {

    private static final String FILA = "vortex.auditoria.queue";

    @Mock
    private QueueMonitoringService queueMonitoringService;

    @InjectMocks
    private QueueController queueController;

    @Test
    void listsTheQueues() {
        List<QueueInfoDTO> filas = List.of(new QueueInfoDTO());
        when(queueMonitoringService.listarFilas()).thenReturn(filas);

        ResponseEntity<List<QueueInfoDTO>> response = queueController.listarFilas();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(filas, response.getBody());
    }

    @Test
    void listingAnswers500WhenTheServiceFails() {
        when(queueMonitoringService.listarFilas()).thenThrow(new IllegalStateException("falha"));

        ResponseEntity<List<QueueInfoDTO>> response = queueController.listarFilas();

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void returnsTheQueueInfo() {
        QueueInfoDTO fila = new QueueInfoDTO();
        when(queueMonitoringService.obterInformacoesFila(FILA)).thenReturn(fila);

        ResponseEntity<QueueInfoDTO> response = queueController.obterInformacoesFila(FILA);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(fila, response.getBody());
    }

    @Test
    void unknownQueueAnswers404() {
        when(queueMonitoringService.obterInformacoesFila(FILA)).thenReturn(null);

        ResponseEntity<QueueInfoDTO> response = queueController.obterInformacoesFila(FILA);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void queueInfoAnswers500WhenTheServiceFails() {
        when(queueMonitoringService.obterInformacoesFila(FILA)).thenThrow(new IllegalStateException("falha"));

        ResponseEntity<QueueInfoDTO> response = queueController.obterInformacoesFila(FILA);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void returnsTheSystemStatus() {
        Map<String, Object> status = Map.of("rabbitmqStatus", "DISABLED");
        when(queueMonitoringService.obterStatusSistema()).thenReturn(status);

        ResponseEntity<Object> response = queueController.obterStatusSistema();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(status, response.getBody());
    }

    @Test
    void systemStatusAnswers500WhenTheServiceFails() {
        when(queueMonitoringService.obterStatusSistema()).thenThrow(new IllegalStateException("falha"));

        ResponseEntity<Object> response = queueController.obterStatusSistema();

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void returnsTheMessagesRead() {
        Map<String, Object> resultado = Map.of("status", "QUEUE_EMPTY");
        when(queueMonitoringService.buscarMensagens(FILA, 3)).thenReturn(resultado);

        ResponseEntity<Map<String, Object>> response = queueController.buscarMensagens(FILA, 3);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(resultado, response.getBody());
    }

    @Test
    void readingMessagesAnswers500WhenTheServiceFails() {
        when(queueMonitoringService.buscarMensagens(FILA, 3)).thenThrow(new IllegalStateException("falha"));

        ResponseEntity<Map<String, Object>> response = queueController.buscarMensagens(FILA, 3);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void returnsThePublishResult() {
        Map<String, Object> mensagem = Map.of("a", 1);
        Map<String, Object> resultado = Map.of("status", "SUCCESS");
        when(queueMonitoringService.publicarMensagemTeste(FILA, mensagem)).thenReturn(resultado);

        ResponseEntity<Map<String, Object>> response = queueController.publicarMensagemTeste(FILA, mensagem);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(resultado, response.getBody());
    }

    @Test
    void publishingAnswers500WhenTheServiceFails() {
        Map<String, Object> mensagem = Map.of("a", 1);
        when(queueMonitoringService.publicarMensagemTeste(FILA, mensagem)).thenThrow(new IllegalStateException("falha"));

        ResponseEntity<Map<String, Object>> response = queueController.publicarMensagemTeste(FILA, mensagem);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNull(response.getBody());
    }
}
