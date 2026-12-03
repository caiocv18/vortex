package br.com.vortex.application.service;

import br.com.vortex.application.dto.AlertaEstoqueEventDTO;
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
 * O serviço ainda é um stub: o único efeito observável de cada método é a linha de log com o id do evento.
 */
class IntegracaoExternaServiceCoverageTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(IntegracaoExternaService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final IntegracaoExternaService service = new IntegracaoExternaService();
    private Level nivelAnterior;

    @BeforeEach
    void setUp() {
        nivelAnterior = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        logger.setLevel(nivelAnterior);
    }

    @Test
    void movementSyncIsLoggedWithTheMovementId() {
        MovimentoEstoqueEventDTO movimento = new MovimentoEstoqueEventDTO();
        movimento.setMovimentoId(9L);

        service.sincronizarMovimentoEstoque(movimento);

        assertLog(0, Level.INFO, "Sincronizando movimento com sistemas externos: 9");
        assertEquals(1, appender.list.size());
    }

    @Test
    void replenishmentIsInfoAndUrgentTicketIsWarning() {
        AlertaEstoqueEventDTO alerta = new AlertaEstoqueEventDTO();
        alerta.setProdutoId(3L);

        service.criarPedidoReposicaoAutomatico(alerta);
        service.criarTicketUrgente(alerta);

        assertLog(0, Level.INFO, "Criando pedido de reposição automático para produto: 3");
        assertLog(1, Level.WARN, "Criando ticket urgente para produto: 3");
        assertEquals(2, appender.list.size());
    }

    @Test
    void productSyncUpdateAndRemovalCarryTheProductId() {
        ProdutoEventDTO produto = new ProdutoEventDTO();
        produto.setProdutoId(11L);

        service.sincronizarProdutoExterno(produto);
        service.atualizarProdutoExterno(produto);
        service.removerProdutoExterno(produto);

        assertLog(0, Level.INFO, "Sincronizando produto com catálogo externo: 11");
        assertLog(1, Level.INFO, "Atualizando produto em sistemas externos: 11");
        assertLog(2, Level.INFO, "Removendo produto de sistemas externos: 11");
        assertEquals(3, appender.list.size());
    }

    private void assertLog(int indice, Level nivel, String mensagem) {
        assertEquals(nivel, appender.list.get(indice).getLevel());
        assertEquals(mensagem, appender.list.get(indice).getFormattedMessage());
    }
}
