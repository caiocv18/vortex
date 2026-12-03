package br.com.vortex.application.service;

import br.com.vortex.application.dto.AuditoriaEventDTO;
import br.com.vortex.application.dto.MovimentoEstoqueEventDTO;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * O serviço ainda é um stub: nenhuma operação é suspeita, e o resto só registra o evento no log.
 */
class AnalyticsServiceCoverageTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(AnalyticsService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final AnalyticsService service = new AnalyticsService();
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
    void movementAnalyticsIsLoggedWithTheMovementId() {
        MovimentoEstoqueEventDTO movimento = new MovimentoEstoqueEventDTO();
        movimento.setMovimentoId(5L);

        service.processarMovimentoEstoque(movimento);

        assertLog(0, Level.INFO, "Processando analytics para movimento: 5");
    }

    @Test
    void noOperationIsSuspiciousYet() {
        AuditoriaEventDTO auditoria = new AuditoriaEventDTO();
        auditoria.setAcao("DELETE_PRODUTO");

        assertFalse(service.isOperacaoSuspeita(auditoria));
        assertLog(0, Level.DEBUG, "Verificando operação suspeita: DELETE_PRODUTO");
    }

    @Test
    void auditAndComplianceAreLoggedAtDebugWithTheAction() {
        AuditoriaEventDTO auditoria = new AuditoriaEventDTO();
        auditoria.setAcao("LOGIN");

        service.registrarAuditoria(auditoria);
        service.atualizarMetricasCompliance(auditoria);

        assertLog(0, Level.DEBUG, "Registrando auditoria: LOGIN");
        assertLog(1, Level.DEBUG, "Atualizando métricas de compliance: LOGIN");
        assertEquals(2, appender.list.size());
    }

    private void assertLog(int indice, Level nivel, String mensagem) {
        assertEquals(nivel, appender.list.get(indice).getLevel());
        assertEquals(mensagem, appender.list.get(indice).getFormattedMessage());
    }
}
