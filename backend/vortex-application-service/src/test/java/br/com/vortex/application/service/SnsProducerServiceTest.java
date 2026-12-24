package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import io.awspring.cloud.sns.core.SnsNotification;
import io.awspring.cloud.sns.core.SnsOperations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Cada evento vai ao mesmo tópico, com o eventType repetido como atributo para as filter policies. */
class SnsProducerServiceTest {

    private static final String TOPICO = "arn:aws:sns:us-east-1:000000000000:vortex-events";

    private SnsOperations sns;
    private SnsProducerService service;

    @BeforeEach
    void setUp() {
        sns = mock(SnsOperations.class);
        service = new SnsProducerService(sns);
        ReflectionTestUtils.setField(service, "topicoEventos", TOPICO);
        ReflectionTestUtils.setField(service, "fallbackEnabled", true);
    }

    @Test
    void cadaTipoDeEventoVaiAoTopicoComOEventTypeComoAtributo() {
        MovimentoEstoqueEventDTO movimento = new MovimentoEstoqueEventDTO();
        ProdutoEventDTO produto = new ProdutoEventDTO();
        AlertaEstoqueEventDTO alerta = new AlertaEstoqueEventDTO();
        AuditoriaEventDTO auditoria = new AuditoriaEventDTO();

        service.enviarMovimento(movimento);
        service.enviarProduto(produto);
        service.enviarAlerta(alerta);
        service.enviarAuditoria(auditoria);

        ArgumentCaptor<SnsNotification<?>> enviadas = ArgumentCaptor.captor();
        verify(sns, times(4)).sendNotification(eq(TOPICO), enviadas.capture());
        assertEquals(List.of(movimento, produto, alerta, auditoria),
                enviadas.getAllValues().stream().map(SnsNotification::getPayload).toList());
        assertEquals(List.of("MOVIMENTO_ESTOQUE", "PRODUTO_EVENT", "ALERTA_ESTOQUE", "AUDITORIA"),
                enviadas.getAllValues().stream().map(n -> n.getHeaders().get("eventType")).toList());
    }

    @Test
    void falhaDoSnsComFallbackSoRegistra() {
        doThrow(new IllegalStateException("sns fora")).when(sns).sendNotification(anyString(), any());

        assertDoesNotThrow(() -> service.enviarMovimento(new MovimentoEstoqueEventDTO()));
    }

    @Test
    void falhaDoSnsSemFallbackPropagaComACausa() {
        IllegalStateException causa = new IllegalStateException("sns fora");
        doThrow(causa).when(sns).sendNotification(anyString(), any());
        ReflectionTestUtils.setField(service, "fallbackEnabled", false);
        MovimentoEstoqueEventDTO movimento = new MovimentoEstoqueEventDTO();

        IllegalStateException erro =
                assertThrows(IllegalStateException.class, () -> service.enviarMovimento(movimento));
        assertSame(causa, erro.getCause());
    }

    @Test
    void identificaOBroker() {
        assertEquals("SNS", service.getType());
        assertTrue(service.isAvailable());
        assertTrue(service.isEnabled());
        assertTrue(service.isFallbackEnabled());
    }
}
