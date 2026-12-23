package br.com.vortex.application.service;

import br.com.vortex.application.config.PostgresContainerSupport;
import br.com.vortex.application.dto.LucroPorProdutoDTO;
import br.com.vortex.application.dto.ProdutoPorTipoDTO;
import br.com.vortex.application.exception.ResourceNotFoundException;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Quantos comandos SQL cada relatório manda ao banco, e se os valores continuam os de sempre.
 *
 * <p>Roda sobre o seed do perfil {@code perf} (2.000 produtos, 20.000 movimentos), o mesmo banco da carga do k6 em
 * docs/performance/n-plus-one.md. A contagem vem das estatísticas do Hibernate, ligadas só aqui, e é exata: um
 * relatório que volte a fazer uma consulta por produto falha, e um que passe de 1 para 2 consultas também.
 *
 * <p>O oráculo dos valores é SQL puro, com uma subconsulta por produto: a mesma conta das consultas que o relatório
 * fazia antes da projeção, escrita de outra forma que a consulta do código, para que um erro de JOIN não se repita
 * no teste. A comparação é pelo {@code equals} dos DTOs, então a escala do {@link BigDecimal} conta: escala
 * diferente seria JSON diferente.
 *
 * <p>Banco próprio, {@code vortex_perf_relatorios}, no container dos outros testes de PostgreSQL: o
 * {@code vortex_perf} é do {@code PerfProfileSeedTest} e criar o mesmo nome duas vezes falharia.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@ActiveProfiles({"postgres", "perf"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class RelatorioServiceQueryCountTest extends PostgresContainerSupport {

    private static final String DATABASE = "vortex_perf_relatorios";

    static {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             java.sql.Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + DATABASE);
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void reportDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + DATABASE));
    }

    @Autowired
    private RelatorioService relatorioService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private Statistics statistics;

    @BeforeEach
    void enableStatistics() {
        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        assertEquals(true, statistics.isStatisticsEnabled(), "hibernate.generate_statistics is off");
    }

    @Test
    void profitReportIsOneStatement() {
        assertEquals(1, statementsOf(relatorioService::gerarRelatorioLucroPorProduto));
    }

    @Test
    void reportByTypeIsTwoStatements() {
        assertEquals(2, statementsOf(() -> relatorioService.gerarRelatorioProdutosPorTipo(1L)));
    }

    @Test
    void unknownProductTypeIsNotFoundBeforeTheProjectionRuns() {
        statistics.clear();
        assertThrows(ResourceNotFoundException.class, () -> relatorioService.gerarRelatorioProdutosPorTipo(999L));
        assertEquals(1, statistics.getPrepareStatementCount());
    }

    @Test
    void profitReportMatchesThePerProductFormula() {
        List<LucroPorProdutoDTO> esperado = jdbc.query("""
                SELECT p.id, p.descricao,
                       (SELECT SUM(m.quantidade_movimentada) FROM movimento_estoque m
                         WHERE m.produto_id = p.id AND m.tipo_movimentacao = 'SAIDA') AS unidades,
                       (SELECT SUM(m.valor_venda * m.quantidade_movimentada) FROM movimento_estoque m
                         WHERE m.produto_id = p.id AND m.tipo_movimentacao = 'SAIDA') AS receita,
                       (SELECT SUM(m.valor_venda * m.quantidade_movimentada)
                               - SUM(p.valor_fornecedor * m.quantidade_movimentada) FROM movimento_estoque m
                         WHERE m.produto_id = p.id AND m.tipo_movimentacao = 'SAIDA') AS lucro
                  FROM produto p ORDER BY p.id""",
                (rs, i) -> new LucroPorProdutoDTO(rs.getLong("id"), rs.getString("descricao"),
                        rs.getLong("unidades"),
                        rs.getBigDecimal("receita") == null ? BigDecimal.ZERO : rs.getBigDecimal("receita"),
                        rs.getBigDecimal("lucro") == null ? BigDecimal.ZERO : rs.getBigDecimal("lucro")));

        assertEquals(2_000, esperado.size());
        assertEquals(esperado, relatorioService.gerarRelatorioLucroPorProduto());
    }

    @Test
    void reportByTypeMatchesThePerProductCount() {
        List<ProdutoPorTipoDTO> esperado = jdbc.query("""
                SELECT p.id, p.descricao, p.quantidade_em_estoque,
                       (SELECT COUNT(*) FROM movimento_estoque m
                         WHERE m.produto_id = p.id AND m.tipo_movimentacao = 'SAIDA') AS saidas
                  FROM produto p WHERE p.tipo_produto_id = 3 ORDER BY p.id""",
                (rs, i) -> new ProdutoPorTipoDTO(rs.getLong("id"), rs.getString("descricao"),
                        rs.getInt("saidas"), rs.getInt("quantidade_em_estoque")));

        assertEquals(200, esperado.size());
        assertEquals(esperado, relatorioService.gerarRelatorioProdutosPorTipo(3L));
    }

    @Test
    void productWithoutSalesReportsZeroNotNull() {
        // Desfeito no fim do teste (@Transactional): o seed não tem produto sem saída
        jdbc.update("INSERT INTO produto (id, descricao, valor_fornecedor, quantidade_em_estoque, tipo_produto_id)"
                + " VALUES (900001, 'Never sold', 12.50, 7, 4)");

        LucroPorProdutoDTO lucro = profitOf(900001L);
        assertEquals(new LucroPorProdutoDTO(900001L, "Never sold", 0L, BigDecimal.ZERO, BigDecimal.ZERO), lucro);

        ProdutoPorTipoDTO porTipo = relatorioService.gerarRelatorioProdutosPorTipo(4L).stream()
                .filter(dto -> dto.getId() == 900001L).findFirst().orElseThrow();
        assertEquals(new ProdutoPorTipoDTO(900001L, "Never sold", 0, 7), porTipo);
    }

    /** Cada saída cabe num INTEGER, a soma delas não. Vale também no H2: ver o RelatorioControllerTest. */
    @Test
    void unitsSoldMayPassTheLargestInteger() {
        jdbc.update("INSERT INTO produto (id, descricao, valor_fornecedor, quantidade_em_estoque, tipo_produto_id)"
                + " VALUES (900002, 'Best seller', 10.00, 0, 4)");
        for (long id = 900001; id <= 900002; id++) {
            jdbc.update("INSERT INTO movimento_estoque (id, data_movimento, tipo_movimentacao, quantidade_movimentada,"
                    + " valor_venda, produto_id) VALUES (?, CURRENT_TIMESTAMP, 'SAIDA', 2147483647, 13.50, 900002)", id);
        }

        LucroPorProdutoDTO lucro = profitOf(900002L);

        assertEquals(new LucroPorProdutoDTO(900002L, "Best seller", 4294967294L, new BigDecimal("57982058469.00"),
                new BigDecimal("15032385529.00")), lucro);
    }

    /** O preço fica na saída, e o custo é o de hoje: quando ele muda, só o lucro muda. */
    @Test
    void aNewSupplierPriceChangesTheProfitAndNotTheRevenue() {
        jdbc.update("INSERT INTO produto (id, descricao, valor_fornecedor, quantidade_em_estoque, tipo_produto_id)"
                + " VALUES (900003, 'Repriced', 10.00, 0, 4)");
        jdbc.update("INSERT INTO movimento_estoque (id, data_movimento, tipo_movimentacao, quantidade_movimentada,"
                + " valor_venda, produto_id) VALUES (900003, CURRENT_TIMESTAMP, 'SAIDA', 4, 13.50, 900003)");
        assertEquals(repriced("14.00"), profitOf(900003L));

        jdbc.update("UPDATE produto SET valor_fornecedor = 15.00 WHERE id = 900003");

        assertEquals(repriced("-6.00"), profitOf(900003L));
    }

    private static LucroPorProdutoDTO repriced(String lucro) {
        return new LucroPorProdutoDTO(900003L, "Repriced", 4L, new BigDecimal("54.00"), new BigDecimal(lucro));
    }

    private LucroPorProdutoDTO profitOf(Long produtoId) {
        return relatorioService.gerarRelatorioLucroPorProduto().stream()
                .filter(dto -> dto.getId().equals(produtoId)).findFirst().orElseThrow();
    }

    private long statementsOf(Supplier<?> report) {
        statistics.clear();
        report.get();
        return statistics.getPrepareStatementCount();
    }
}
