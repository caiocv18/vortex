package br.com.vortex.application.controller;

import br.com.vortex.application.controller.RelatorioController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// O bean é o proxy da segurança de método: a leitura roda com o papel mais fraco que lê
@SpringBootTest
@ActiveProfiles("test")
@WithMockUser(roles = "VIEWER")
class RelatorioControllerTest {

    @Autowired
    private RelatorioController relatorioController;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void testControllerLoads() {
        // This test will pass if the controller is autowired successfully
        assertNotNull(relatorioController);
    }

    @Test
    void testGerarRelatorioLucroPorProduto() {
        // This test will verify that we can generate a profit report by product
        ResponseEntity<?> response = relatorioController.gerarRelatorioLucroPorProduto();

        // Assert
        assertNotNull(response);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
    }

    /** Cada saída cabe num INTEGER, a soma delas não. O PostgreSQL tem o mesmo caso no RelatorioServiceQueryCountTest. */
    @Test
    @Transactional
    void unitsSoldMayPassTheLargestInteger() {
        for (long id = 900001; id <= 900002; id++) {
            jdbc.update("INSERT INTO movimento_estoque (id, data_movimento, tipo_movimentacao, quantidade_movimentada,"
                    + " valor_venda, produto_id) VALUES (?, CURRENT_TIMESTAMP, 'SAIDA', 2147483647, 13.50, 1)", id);
        }
        Long esperado = jdbc.queryForObject("SELECT SUM(CAST(quantidade_movimentada AS BIGINT)) FROM movimento_estoque"
                + " WHERE produto_id = 1 AND tipo_movimentacao = 'SAIDA'", Long.class);

        Long total = relatorioController.gerarRelatorioLucroPorProduto().getBody().stream()
                .filter(linha -> linha.getId() == 1L).findFirst().orElseThrow().getTotalUnidadesVendidas();

        assertTrue(total > 2L * Integer.MAX_VALUE - 1, () -> "total: " + total);
        assertEquals(esperado, total);
    }
}
