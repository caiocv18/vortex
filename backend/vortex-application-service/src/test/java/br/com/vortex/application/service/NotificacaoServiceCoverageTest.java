package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import br.com.vortex.application.dto.ProdutoEventDTO;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * O serviço ainda é um stub: o único efeito observável de cada método é a linha de log com o dado do evento.
 */
class NotificacaoServiceCoverageTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(NotificacaoService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final NotificacaoService service = new NotificacaoService();
    private Level nivelAnterior;

    @BeforeEach
    void setUp() {
        nivelAnterior = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(nivelAnterior);
    }

    @Test
    void stockAlertsAreLoggedWithTheirMessageAndType() {
        AlertaEstoqueEventDTO alerta = new AlertaEstoqueEventDTO();
        alerta.setMensagem("estoque baixo");
        alerta.setTipoAlerta("ESTOQUE_BAIXO");

        service.enviarAlertaEstoque(alerta);
        service.atualizarDashboardAlertas(alerta);

        assertLog(0, Level.INFO, "Enviando alerta de estoque: estoque baixo");
        assertLog(1, Level.INFO, "Atualizando dashboard com alerta: ESTOQUE_BAIXO");
        assertEquals(2, appender.list.size());
    }

    @Test
    void dashboardMovementIsLoggedAtDebug() {
        MovimentoEstoqueEventDTO movimento = new MovimentoEstoqueEventDTO();
        movimento.setMovimentoId(7L);

        service.atualizarDashboard(movimento);

        assertLog(0, Level.DEBUG, "Atualizando dashboard com movimento: 7");
    }

    @Test
    void securityAlertIsLoggedAsWarningWithTheAction() {
        AuditoriaEventDTO auditoria = new AuditoriaEventDTO();
        auditoria.setAcao("DELETE_PRODUTO");

        service.enviarAlertaSeguranca(auditoria);

        assertLog(0, Level.WARN, "Enviando alerta de segurança: DELETE_PRODUTO");
    }

    @Test
    void productNotificationsCarryTheProductId() {
        ProdutoEventDTO produto = new ProdutoEventDTO();
        produto.setProdutoId(42L);

        service.notificarNovoProduto(produto);
        service.notificarMudancaPreco(produto);
        service.notificarProdutoDescontinuado(produto);

        assertLog(0, Level.INFO, "Notificando novo produto: 42");
        assertLog(1, Level.INFO, "Notificando mudança de preço: 42");
        assertLog(2, Level.INFO, "Notificando produto descontinuado: 42");
        assertEquals(3, appender.list.size());
    }

    private void assertLog(int indice, Level nivel, String mensagem) {
        assertEquals(nivel, appender.list.get(indice).getLevel());
        assertEquals(mensagem, appender.list.get(indice).getFormattedMessage());
    }
}
