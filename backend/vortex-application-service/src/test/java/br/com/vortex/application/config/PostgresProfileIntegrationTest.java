package br.com.vortex.application.config;

import br.com.vortex.application.dto.ResumoSaidasDTO;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.service.AuthServiceClient;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * O perfil {@code postgres} sozinho (sem o {@code test}, que traria o H2) contra um PostgreSQL 18 real: o Flyway
 * cria o esquema (V1 e V3 a V7) e semeia (V2), o Hibernate valida, e a API grava e lê pela porta HTTP com a cadeia de
 * segurança real. Só o validate-token do serviço de autorização é simulado (o token é o nome do papel).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("postgres")
@AutoConfigureRestTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresProfileIntegrationTest extends PostgresContainerSupport {

    private static final String SEED = "db/migration/postgres/V2__seed_demo_data.sql";
    private static final List<String> SEQUENCES = List.of("tipo_produto_seq", "produto_seq", "movimento_estoque_seq");
    /** Contagem total, contagem das linhas do seed e posição da sequence contra o MAX(id), por tabela. */
    private static final List<TableQueries> TABLES = List.of(
            new TableQueries("tipo_produto", 10,
                    "SELECT COUNT(*) FROM tipo_produto",
                    "SELECT COUNT(*) FROM tipo_produto WHERE id BETWEEN 1 AND 10",
                    "SELECT (SELECT last_value FROM tipo_produto_seq) >= (SELECT MAX(id) FROM tipo_produto)"),
            new TableQueries("produto", 20,
                    "SELECT COUNT(*) FROM produto",
                    "SELECT COUNT(*) FROM produto WHERE id BETWEEN 1 AND 20",
                    "SELECT (SELECT last_value FROM produto_seq) >= (SELECT MAX(id) FROM produto)"),
            new TableQueries("movimento_estoque", 20,
                    "SELECT COUNT(*) FROM movimento_estoque",
                    "SELECT COUNT(*) FROM movimento_estoque WHERE id BETWEEN 1 AND 20",
                    "SELECT (SELECT last_value FROM movimento_estoque_seq) >= (SELECT MAX(id) FROM movimento_estoque)"));
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    @Autowired
    private RestTestClient client;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private Flyway flyway;

    @Autowired
    private MovimentoEstoqueRepository movimentoEstoqueRepository;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    @BeforeEach
    void eachTokenValidatesAsTheRoleItNames() {
        when(authServiceClient.validateToken(anyString())).thenAnswer(invocation -> CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "postgres-test", "userId", "1",
                        "roles", List.of(invocation.getArgument(0, String.class)))));
    }

    @Test
    void applicationRunsOnPostgresWithTheFlywaySchema() {
        String product = jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName());
        Integer major = jdbc.execute((ConnectionCallback<Integer>) c -> c.getMetaData().getDatabaseMajorVersion());

        assertEquals("PostgreSQL", product);
        assertEquals(18, major);
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7"), jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",
                String.class));
    }

    /** A consulta agregada da previsão de demanda: o H2 dos outros testes não prova o SQL no PostgreSQL. */
    @Test
    void outgoingMovementsAreSummarizedFromADate() {
        LocalDateTime sale = LocalDateTime.of(2023, 1, 10, 13, 0);

        assertEquals(new ResumoSaidasDTO(4L, 1L, sale, sale),
                movimentoEstoqueRepository.resumirSaidasDesde(9L, sale));
        assertEquals(new ResumoSaidasDTO(0L, 0L, null, null),
                movimentoEstoqueRepository.resumirSaidasDesde(9L, sale.plusSeconds(1)));
    }

    @Test
    void seedIsPresentWithItsAccentsAndTheSequencesAhead() {
        for (TableQueries table : TABLES) {
            assertEquals(table.seededRows(), jdbc.queryForObject(table.countSeeded(), Integer.class), table.name());
            assertEquals(Boolean.TRUE, jdbc.queryForObject(table.sequenceAhead(), Boolean.class),
                    table.name() + "_seq atrás do MAX(id): o próximo insert colidiria com o seed");
        }
        assertEquals("Eletrônicos", jdbc.queryForObject("SELECT nome FROM tipo_produto WHERE id = 1", String.class));
    }

    @Test
    void seedCanRunAgainWithoutDuplicatingOrRewinding() {
        // Um id consumido sem linha deixa cada sequence à frente do MAX(id): um setval para trás apareceria aqui
        SEQUENCES.forEach(sequence -> jdbc.queryForObject("SELECT nextval(?::regclass)", Long.class, sequence));
        List<Integer> rowsBefore = countAllRows();
        List<Long> sequencesBefore = lastValues();

        runSeedScript();

        assertEquals(rowsBefore, countAllRows());
        assertEquals(sequencesBefore, lastValues(), "o seed rebobinou uma sequence");
    }

    /**
     * Cada boot chama o migrate do Flyway. Como o seed é a V2, aplicada uma vez só, um boot depois de a demo apagar
     * uma linha do seed não a repõe (um movimento reposto voltaria sem o efeito no estoque que o DELETE desfez) e
     * não rebobina sequence nenhuma (um setval para trás reemitiria ids já usados).
     */
    @Test
    void aRestartKeepsWhatTheDemoDeletedAndNeverReusesAnId() {
        // O produto 20 do seed não tem movimento, então quem escreve pode apagá-lo
        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/produtos/20", null).getStatus());
        long deleted = Long.parseLong(create("/api/produtos", produto("Produto apagado antes do boot")));
        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/produtos/" + deleted, null).getStatus());
        try {
            flyway.migrate();

            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM produto WHERE id = 20", Integer.class),
                    "o boot repôs uma linha do seed que a demo apagou");
            String next = create("/api/produtos", produto("Produto criado depois do boot"));
            assertTrue(Long.parseLong(next) > deleted, "o boot rebobinou a sequence e reemitiu um id já usado");
            assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/produtos/" + next, null).getStatus());
        } finally {
            // Devolve o produto 20 às outras classes; o script pula o resto, que já existe
            runSeedScript();
        }
    }

    @Test
    void writerManagesTipoProdutoWithAnIdAfterTheSeed() {
        long seededMax = jdbc.queryForObject("SELECT MAX(id) FROM tipo_produto", Long.class);

        String path = "/api/tipos-produto/" + create("/api/tipos-produto", Map.of("nome", "Tipo criado no PostgreSQL"));

        assertTrue(Long.parseLong(path.substring(path.lastIndexOf('/') + 1)) > seededMax, "o id novo colidiria com o seed");
        assertEquals(HttpStatus.OK, send(HttpMethod.GET, path, null).getStatus());
        assertEquals(HttpStatus.OK, send(HttpMethod.PUT, path, Map.of("nome", "Tipo alterado no PostgreSQL")).getStatus());
        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, path, null).getStatus());
        assertEquals(HttpStatus.NOT_FOUND, send(HttpMethod.GET, path, null).getStatus());
    }

    @Test
    void movementsUpdateStockAndReportsReadThemOnPostgres() {
        String produtoId = create("/api/produtos", produto("Produto do teste no PostgreSQL"));
        String entrada = create("/api/movimentos",
                Map.of("tipoMovimentacao", "ENTRADA", "quantidadeMovimentada", 3, "produtoId", Long.parseLong(produtoId)));
        String saida = create("/api/movimentos",
                Map.of("tipoMovimentacao", "SAIDA", "quantidadeMovimentada", 2, "produtoId", Long.parseLong(produtoId)));

        EntityExchangeResult<Map<String, Object>> produto = client.get().uri("/api/produtos/{id}", produtoId)
                .headers(h -> h.addAll(bearer("USER"))).exchange().returnResult(JSON_OBJECT);
        assertEquals(HttpStatus.OK, produto.getStatus());
        assertNotNull(produto.getResponseBody());
        assertEquals(6, ((Number) produto.getResponseBody().get("quantidadeEmEstoque")).intValue());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM movimento_estoque WHERE id = ? AND valor_venda > 0", Integer.class, Long.parseLong(saida)));
        assertEquals(HttpStatus.OK, send(HttpMethod.GET, "/api/relatorios/lucro-por-produto", null).getStatus());

        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/movimentos/" + saida, null).getStatus());
        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/movimentos/" + entrada, null).getStatus());
        assertEquals(HttpStatus.NO_CONTENT, send(HttpMethod.DELETE, "/api/produtos/" + produtoId, null).getStatus());
    }

    /**
     * As listas paginadas no PostgreSQL: o filtro sem diferenciar maiúsculas (UPPER/LOWER com LIKE e escape), o
     * filtro por tipo combinado com o da descrição do produto e a contagem da página rodam no dialeto real.
     */
    @Test
    void pagedListsFilterOnPostgres() {
        Map<String, Object> produtos = getJson("/api/produtos?q={q}&size={size}", "NOTEBOOK", 5);
        assertEquals(List.of("Notebook Dell Inspiron"), field(content(produtos), "descricao"));
        assertEquals(1, ((Number) page(produtos).get("totalElements")).intValue());
        assertEquals(5, ((Number) page(produtos).get("size")).intValue());

        Map<String, Object> saidas = getJson("/api/movimentos?q={q}&tipo={tipo}", "smartphone", "SAIDA");
        assertEquals(List.of("Smartphone Samsung Galaxy S21"), field(content(saidas), "produtoDescricao").stream()
                .distinct().toList());
        assertEquals(List.of("SAIDA"), field(content(saidas), "tipoMovimentacao").stream().distinct().toList());

        Map<String, Object> nenhum = getJson("/api/movimentos?q={q}", "100%_inexistente");
        assertEquals(0, ((Number) page(nenhum).get("totalElements")).intValue());
    }

    private Map<String, Object> getJson(String url, Object... uriVariables) {
        EntityExchangeResult<Map<String, Object>> response = client.get().uri(url, uriVariables)
                .headers(h -> h.addAll(bearer("VIEWER"))).exchange().returnResult(JSON_OBJECT);
        assertEquals(HttpStatus.OK, response.getStatus(), "GET " + url + ": " + response.getResponseBody());
        assertNotNull(response.getResponseBody());
        return response.getResponseBody();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> content(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("content");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> page(Map<String, Object> body) {
        return (Map<String, Object>) body.get("page");
    }

    private static List<Object> field(List<Map<String, Object>> items, String name) {
        return items.stream().map(item -> item.get(name)).toList();
    }

    /** Produto com 5 unidades em estoque, do tipo 1 do seed. */
    private static Map<String, Object> produto(String descricao) {
        return Map.of("descricao", descricao, "valorFornecedor", 10.5, "quantidadeEmEstoque", 5, "tipoProdutoId", 1);
    }

    private List<Integer> countAllRows() {
        return TABLES.stream().map(table -> jdbc.queryForObject(table.countAll(), Integer.class)).toList();
    }

    private List<Long> lastValues() {
        return SEQUENCES.stream()
                .map(sequence -> jdbc.queryForObject(
                        "SELECT last_value FROM pg_sequences WHERE schemaname = 'public' AND sequencename = ?",
                        Long.class, sequence))
                .toList();
    }

    private void runSeedScript() {
        ResourceDatabasePopulator seed = new ResourceDatabasePopulator(new ClassPathResource(SEED));
        seed.setSqlScriptEncoding("UTF-8");
        seed.execute(dataSource);
    }

    /** POST como USER que precisa dar 201; devolve o id criado. */
    private String create(String path, Map<String, Object> body) {
        EntityExchangeResult<Map<String, Object>> created = client.post().uri(path)
                .headers(h -> h.addAll(bearer("USER"))).body(body).exchange().returnResult(JSON_OBJECT);
        assertEquals(HttpStatus.CREATED, created.getStatus(), "POST " + path + ": " + created.getResponseBody());
        assertNotNull(created.getResponseBody());
        return String.valueOf(created.getResponseBody().get("id"));
    }

    private EntityExchangeResult<String> send(HttpMethod method, String path, Object body) {
        RestTestClient.RequestBodySpec request = client.method(method).uri(path)
                .headers(h -> h.addAll(bearer("USER")));
        // O body(...) do RestTestClient não aceita null: sem corpo, a requisição sai sem chamá-lo
        return (body == null ? request : request.body(body)).exchange().returnResult(String.class);
    }

    private static HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private record TableQueries(String name, int seededRows, String countAll, String countSeeded, String sequenceAhead) {
    }
}
