package br.com.vortex.application.service;

import br.com.vortex.application.dto.ProdutoEventDTO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class EventosNegocioHandlerCoverageTest {

    private final NotificacaoService notificacao = mock(NotificacaoService.class);
    private final IntegracaoExternaService integracao = mock(IntegracaoExternaService.class);
    private final EventosNegocioHandler handler =
            new EventosNegocioHandler(notificacao, mock(AnalyticsService.class), integracao);

    @Test
    void anUpdateWithoutPreviousDataSyncsButNotifiesNoPriceChange() {
        ProdutoEventDTO event = new ProdutoEventDTO();
        event.setAction("UPDATED");
        event.setProdutoId(7L);
        event.setValorFornecedor(new BigDecimal("12.00"));

        handler.eventoProduto(event);

        verify(integracao).atualizarProdutoExterno(event);
        verify(notificacao, never()).notificarMudancaPreco(any());
    }
}
