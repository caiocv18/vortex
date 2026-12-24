package br.com.vortex.application.mcp;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.Reposicao;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.ReposicaoRepository;
import br.com.vortex.application.service.AuthServiceClient;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.RelatorioService;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * O servidor MCP pela porta HTTP, com o cliente do MCP SDK e a cadeia de segurança real. Só o validate-token do
 * serviço de autorização é simulado: o token é o nome do papel.
 *
 * <p>{@link #PAPEIS_POR_TOOL} é a matriz de docs/security/roles.md: uma tool nova sem linha aqui falha. O
 * {@code EndpointAuthorizationCoverageTest} não a cobre, porque só percorre {@code /api/**}.
 *
 * <p>O cache de métodos fica ligado de propósito: no perfil de teste ele é inativo, e um saldo lido pelo
 * {@code buscarPorId} cacheado passaria sem ninguém notar.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.mcp.server.enabled=true",
        "spring.jpa.properties.hibernate.generate_statistics=true"})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class VortexMcpServerIntegrationTest {

    private static final List<String> PAPEIS = List.of("VIEWER", "USER", "MANAGER", "ADMIN");
    private static final String SEM_PAPEL = "SEM_PAPEL";
    private static final Map<String, List<String>> PAPEIS_POR_TOOL = Map.of(
            "consultar_saldo", PAPEIS,
            "listar_movimentos", PAPEIS,
            "relatorio_produtos_por_tipo", PAPEIS,
            "relatorio_lucro_por_produto", PAPEIS,
            "prever_demanda", PAPEIS,
            "status_filas", List.of("ADMIN"),
            "propor_reposicao", List.of("USER", "MANAGER", "ADMIN"));
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final Map<String, Map<String, Object>> ARGUMENTOS = Map.of(
            "consultar_saldo", Map.of("produtoId", 1),
            "relatorio_produtos_por_tipo", Map.of("tipoProdutoId", 1),
            "prever_demanda", Map.of("produtoId", 1),
            "propor_reposicao", Map.of("produtoId", 18, "quantidade", 1, "justificativa", "teste da matriz",
                    "chaveIdempotencia", "matriz"));
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int porta;
    @Autowired
    private ProdutoService produtoService;
    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;
    @Autowired
    private ProdutoRepository produtoRepository;
    @Autowired
    private MovimentoEstoqueRepository movimentoEstoqueRepository;
    @Autowired
    private ReposicaoRepository reposicaoRepository;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @MockitoBean
    private AuthServiceClient authServiceClient;
    @MockitoSpyBean
    private RelatorioService relatorioService;

    @DynamicPropertySource
    static void apiKey(DynamicPropertyRegistry registry) {
        registry.add("vortex.mcp.api-key", () -> API_KEY);
    }

    @TestConfiguration
    @EnableCaching
    static class CacheLigado {

        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager();
        }
    }

    @BeforeEach
    void cadaTokenValeComoOPapelQueEleNomeia() {
        when(authServiceClient.validateToken(anyString())).thenAnswer(invocation -> {
            String token = invocation.getArgument(0);
            return CompletableFuture.completedFuture(Map.of("valid", true, "username", "mcp-test", "userId", "1",
                    "roles", SEM_PAPEL.equals(token) ? List.of() : List.of(token)));
        });
    }

    @Test
    void publicaSeisToolsDeLeituraEUmaDeEscrita() {
        try (McpSyncClient cliente = conectar("VIEWER")) {
            assertThat(cliente.getServerInfo().name()).isEqualTo("vortex");
            assertThat(cliente.getServerInfo().version()).matches("\\d+\\.\\d+\\.\\d+");
            assertThat(cliente.getServerInstructions()).contains("relatórios, previsão de demanda", "propor_reposicao");

            List<McpSchema.Tool> tools = cliente.listTools().tools();
            assertThat(tools).extracting(McpSchema.Tool::name)
                    .containsExactlyInAnyOrderElementsOf(PAPEIS_POR_TOOL.keySet());
            assertThat(tools).allSatisfy(tool -> {
                assertThat(tool.description()).isNotBlank();
                boolean escreve = tool.name().equals("propor_reposicao");
                assertThat(tool.annotations().readOnlyHint()).as(tool.name()).isEqualTo(!escreve);
                assertThat(tool.annotations().destructiveHint()).as(tool.name()).isEqualTo(escreve);
                assertThat(tool.annotations().idempotentHint()).isTrue();
                assertThat(tool.annotations().openWorldHint()).isFalse();
            });
        }
    }

    @Test
    void oSchemaSoObrigaOIdEDescreveCadaParametro() {
        Map<String, Set<String>> obrigatorios = Map.of(
                "consultar_saldo", Set.of("produtoId"),
                "listar_movimentos", Set.of(),
                "relatorio_produtos_por_tipo", Set.of("tipoProdutoId"),
                "relatorio_lucro_por_produto", Set.of(),
                "prever_demanda", Set.of("produtoId"),
                "status_filas", Set.of(),
                "propor_reposicao", Set.of("produtoId", "quantidade", "justificativa", "chaveIdempotencia"));
        try (McpSyncClient cliente = conectar("VIEWER")) {
            for (McpSchema.Tool tool : cliente.listTools().tools()) {
                JsonNode schema = JSON.valueToTree(tool.inputSchema());
                Set<String> obrigatoriosDaTool = schema.path("required").valueStream()
                        .map(JsonNode::asString).collect(Collectors.toSet());
                assertThat(obrigatoriosDaTool).as(tool.name()).isEqualTo(obrigatorios.get(tool.name()));
                assertThat(schema.path("properties").valueStream()).as(tool.name())
                        .allSatisfy(parametro -> assertThat(parametro.path("description").asString("")).isNotBlank());
            }
        }
    }

    @Test
    void cadaPapelUsaSoAsToolsDaMatriz() {
        for (String papel : PAPEIS) {
            try (McpSyncClient cliente = conectar(papel)) {
                PAPEIS_POR_TOOL.forEach((tool, papeis) -> {
                    McpSchema.CallToolResult resultado = chamar(cliente, tool, ARGUMENTOS.getOrDefault(tool, Map.of()));
                    if (papeis.contains(papel)) {
                        assertThat(resultado.isError()).as(papel + " em " + tool).isNotEqualTo(true);
                    } else {
                        assertRecusado(resultado, papel + " em " + tool);
                    }
                });
            }
        }
    }

    @Test
    void usuarioSemPapelNaoUsaToolNenhuma() {
        try (McpSyncClient cliente = conectar(SEM_PAPEL)) {
            PAPEIS_POR_TOOL.keySet().forEach(tool ->
                    assertRecusado(chamar(cliente, tool, ARGUMENTOS.getOrDefault(tool, Map.of())), tool));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/", "/mcp/outra"})
    void semTokenEhRecusado(String caminho) {
        assertThat(McpHttp.initialize(porta, caminho, null)).isEqualTo(401);
    }

    /** Controle do teste acima: a mesma requisição, com token, é aceita. */
    @Test
    void comTokenEhAceito() {
        assertThat(McpHttp.initialize(porta, "/mcp", "VIEWER")).isEqualTo(200);
    }

    @Test
    void consultaOSaldoDoSeed() {
        JsonNode saldo = ler("consultar_saldo", Map.of("produtoId", 1));

        assertThat(saldo.path("produtoId").asLong()).isEqualTo(1);
        assertThat(saldo.path("quantidadeEmEstoque").asInt()).isEqualTo(10);
        assertThat(saldo.propertyNames()).containsExactlyInAnyOrder("produtoId", "descricao", "quantidadeEmEstoque");
    }

    @Test
    void oSaldoAcompanhaOMovimentoMesmoComOCacheLigado() {
        int antes = produtoService.buscarPorId(3L).getQuantidadeEmEstoque();
        assertThat(ler("consultar_saldo", Map.of("produtoId", 3)).path("quantidadeEmEstoque").asInt()).isEqualTo(antes);

        MovimentoEstoqueDTO entrada = new MovimentoEstoqueDTO();
        entrada.setProdutoId(3L);
        entrada.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        entrada.setQuantidadeMovimentada(7);
        movimentoEstoqueService.criar(entrada, "mcp-test");

        assertThat(produtoService.buscarPorId(3L).getQuantidadeEmEstoque())
                .as("o cache tem de estar ligado, ou este teste não prova nada").isEqualTo(antes);
        assertThat(ler("consultar_saldo", Map.of("produtoId", 3)).path("quantidadeEmEstoque").asInt())
                .isEqualTo(antes + 7);
    }

    @ParameterizedTest(name = "limite {0} traz {1}")
    @CsvSource({"1000, 50", "50, 50", "3, 3", "0, 1", "-5, 1", ", 20"})
    void oLimiteDosMovimentosEhCortadoNaTool(Integer limite, int esperados) {
        garantirMovimentos(60);
        Map<String, Object> argumentos = new HashMap<>();
        if (limite != null) {
            argumentos.put("limite", limite);
        }

        JsonNode resultado = ler("listar_movimentos", argumentos);

        assertThat(resultado.path("movimentos").size()).isEqualTo(esperados);
        assertThat(resultado.path("total").asLong()).isGreaterThanOrEqualTo(60);
        List<String> datas = resultado.path("movimentos").valueStream()
                .map(movimento -> LocalDateTime.parse(movimento.path("dataMovimento").asString()).toString()).toList();
        assertThat(datas.stream().map(LocalDateTime::parse).toList())
                .isSortedAccordingTo((a, b) -> b.compareTo(a));
    }

    @Test
    void filtraPorTrechoDaDescricaoEPorTipo() {
        String descricao = produtoRepository.findById(2L).orElseThrow().getDescricao();

        JsonNode saidas = ler("listar_movimentos", Map.of("q", descricao.toUpperCase(), "tipo", "SAIDA"));

        assertThat(saidas.path("total").asLong()).isEqualTo(1);
        assertThat(saidas.at("/movimentos/0/produtoDescricao").asString()).isEqualTo(descricao);
        assertThat(saidas.at("/movimentos/0/tipoMovimentacao").asString()).isEqualTo("SAIDA");
    }

    @Test
    void osRelatoriosCustamUmaEDuasConsultas() {
        try (McpSyncClient cliente = conectar("VIEWER")) {
            Statistics estatisticas = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

            estatisticas.clear();
            JsonNode lucro = sucesso(chamar(cliente, "relatorio_lucro_por_produto", Map.of()));
            assertThat(estatisticas.getPrepareStatementCount()).isEqualTo(1);
            assertThat(lucro.path("produtos").size()).isEqualTo((int) produtoRepository.count());

            estatisticas.clear();
            JsonNode porTipo = sucesso(chamar(cliente, "relatorio_produtos_por_tipo", Map.of("tipoProdutoId", 1)));
            assertThat(estatisticas.getPrepareStatementCount()).isEqualTo(2);
            assertThat(porTipo.path("produtos").size()).isPositive();
        }
    }

    @Test
    void aPrevisaoSoContaAsSaidasDaJanela() {
        Produto produto = produtoRepository.findById(20L).orElseThrow();
        LocalDateTime agora = LocalDateTime.now(BusinessTime.ZONE).withNano(0);
        LocalDateTime primeira = agora.minusDays(27);
        LocalDateTime ultima = agora.minusDays(1);
        gravar(produto, TipoMovimentacao.SAIDA, 20, primeira);
        gravar(produto, TipoMovimentacao.SAIDA, 8, ultima);
        gravar(produto, TipoMovimentacao.SAIDA, 500, agora.minusDays(29));
        gravar(produto, TipoMovimentacao.ENTRADA, 700, agora.minusDays(2));

        JsonNode previsao = ler("prever_demanda", Map.of("produtoId", 20));

        assertThat(previsao.path("mediaDiaria").decimalValue()).isEqualByComparingTo("1");
        assertThat(previsao.path("janelaDias").asInt()).isEqualTo(28);
        assertThat(previsao.path("fonte").asString()).isEqualTo("media_movel");
        assertThat(previsao.path("saidasNaJanela").asLong()).isEqualTo(2);
        assertThat(LocalDateTime.parse(previsao.path("primeiraSaida").asString())).isEqualTo(primeira);
        assertThat(LocalDateTime.parse(previsao.path("ultimaSaida").asString())).isEqualTo(ultima);
    }

    /** No seed as saídas são de 2023: zero, e as datas nulas dizem por quê. */
    @Test
    void semSaidaNaJanelaAPrevisaoEhZeroSemDatas() {
        JsonNode previsao = ler("prever_demanda", Map.of("produtoId", 1));

        assertThat(previsao.path("mediaDiaria").decimalValue()).isEqualByComparingTo("0");
        assertThat(previsao.path("saidasNaJanela").asLong()).isZero();
        assertThat(previsao.path("primeiraSaida").isNull()).isTrue();
        assertThat(previsao.path("ultimaSaida").isNull()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"consultar_saldo, produtoId, Produto", "prever_demanda, produtoId, Produto",
            "relatorio_produtos_por_tipo, tipoProdutoId, TipoProduto"})
    void recursoInexistenteEhErroLegivel(String tool, String parametro, String recurso) {
        String erro = erro(tool, Map.of(parametro, 999_999));

        assertThat(erro).contains(recurso + " não encontrado com id: '999999'");
    }

    @Test
    void buscaComCaractereNuloDizOQueCorrigir() {
        assertThat(erro("listar_movimentos", Map.of("q", "a\0b"))).contains("'q' não pode ter o caractere nulo");
    }

    @Test
    void erroInesperadoVoltaSoComUmIdQueEstaNoLog(CapturedOutput saida) {
        doThrow(new IllegalArgumentException("SELECT segredo FROM produto", new IllegalStateException("ORA-00942")))
                .when(relatorioService).gerarRelatorioProdutosPorTipo(424_242L);

        String erro = erro("relatorio_produtos_por_tipo", Map.of("tipoProdutoId", 424_242));

        assertThat(erro).contains("Erro interno ao executar a tool. ID do erro: ")
                .doesNotContain("SELECT", "ORA-00942");
        String id = erro.lines().findFirst().orElseThrow().substring("Erro interno ao executar a tool. ID do erro: ".length());
        assertThat(saida).contains(id).contains("SELECT segredo FROM produto");
    }

    /**
     * O argumento falha antes do método, fora do alcance do tratamento de erro da tool: no schema, pelo SDK, ou na
     * conversão, pelo Spring AI, quando o inteiro não cabe no tipo (a mensagem cita só o tipo do JDK e a faixa).
     */
    @ParameterizedTest
    @CsvSource({"listar_movimentos, tipo, TRANSFERENCIA", "listar_movimentos, limite, muitos",
            "consultar_saldo, produtoId, abc", "consultar_saldo, produtoId, 99999999999999999999",
            "listar_movimentos, limite, 99999999999"})
    void argumentoInvalidoNaoMostraDetalheInterno(String tool, String parametro, String valor) {
        String erro = erro(tool, Map.of(parametro, valor.matches("\\d+") ? new BigInteger(valor) : valor));

        assertThat(erro).doesNotContain("br.com.vortex", "tools.jackson", "Exception");
    }

    /** Uma resposta assíncrona terminaria num despacho ASYNC, em que os filtros de autenticação não rodam. */
    @Test
    void asRespostasNaoDeixamErroNoLog(CapturedOutput saida) {
        try (McpSyncClient cliente = conectar("ADMIN")) {
            PAPEIS_POR_TOOL.keySet().forEach(tool -> chamar(cliente, tool, ARGUMENTOS.getOrDefault(tool, Map.of())));
        }

        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                assertThat(saida.getAll().lines().filter(linha -> linha.contains("already committed")
                        || linha.contains("AuthorizationDeniedException"))).isEmpty());
    }

    /** Sem sessão não há teto para um usuário ocupar: ninguém recebe um id que o servidor tenha de guardar. */
    @Test
    void oInitializeNaoAbreSessao() {
        HttpResponse<Void> resposta = McpHttp.enviar(porta, "/mcp", "VIEWER", "POST", McpHttp.corpoDoInitialize());

        assertThat(resposta.statusCode()).isEqualTo(200);
        assertThat(resposta.headers().firstValue("Mcp-Session-Id")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "DELETE"})
    void soOPostTemUso(String metodo) {
        HttpResponse<Void> resposta = McpHttp.enviar(porta, "/mcp", "VIEWER", metodo, BodyPublishers.noBody());

        assertThat(resposta.statusCode()).isEqualTo(405);
        assertThat(resposta.headers().firstValue("Allow")).contains("POST");
    }

    @Test
    void aApiKeyEntraSemJwtEDecideQuandoVemJunto() {
        assertThat(McpHttp.initializeComApiKey(porta, "/mcp", null, API_KEY)).isEqualTo(200);
        assertThat(McpHttp.initializeComApiKey(porta, "/mcp", null, API_KEY + "x")).isEqualTo(401);
        assertThat(McpHttp.initializeComApiKey(porta, "/mcp", "ADMIN", "errada")).isEqualTo(401);
        assertThat(McpHttp.initializeComApiKey(porta, "/mcp", null, "")).isEqualTo(401);
    }

    @Test
    void aApiKeySoValeNoMcp() {
        assertThat(McpHttp.enviar(porta, "/api/produtos", null, API_KEY, "GET", BodyPublishers.noBody()).statusCode())
                .isEqualTo(401);
    }

    @Test
    void aApiKeyTemOPapelUser() {
        try (McpSyncClient cliente = conectar("X-API-Key", API_KEY)) {
            PAPEIS_POR_TOOL.forEach((tool, papeis) -> {
                McpSchema.CallToolResult resultado = chamar(cliente, tool, ARGUMENTOS.getOrDefault(tool, Map.of()));
                if (papeis.contains("USER")) {
                    assertThat(resultado.isError()).as(tool).isNotEqualTo(true);
                } else {
                    assertRecusado(resultado, tool);
                }
            });
        }
    }

    @Test
    void aReposicaoRepetidaSomaUmaVezEGuardaQuemPediu() {
        int antes = produtoRepository.findById(17L).orElseThrow().getQuantidadeEmEstoque();
        Map<String, Object> argumentos = Map.of("produtoId", 17, "quantidade", 6, "justificativa", " saldo baixo ",
                "chaveIdempotencia", "mcp-" + UUID.randomUUID());
        try (McpSyncClient cliente = conectar("X-API-Key", API_KEY)) {
            JsonNode primeira = sucesso(chamar(cliente, "propor_reposicao", argumentos));
            JsonNode segunda = sucesso(chamar(cliente, "propor_reposicao", argumentos));

            assertThat(primeira.path("repetida").asBoolean()).isFalse();
            assertThat(segunda.path("repetida").asBoolean()).isTrue();
            assertThat(segunda.path("movimentoId").asLong()).isEqualTo(primeira.path("movimentoId").asLong());
            assertThat(segunda.path("saldoAtual").asInt()).isEqualTo(antes + 6);
        }
        Reposicao gravada = reposicaoRepository.findByChaveIdempotencia((String) argumentos.get("chaveIdempotencia"))
                .orElseThrow();
        assertThat(gravada.getUsuario()).isEqualTo("mcp:agente");
        assertThat(gravada.getJustificativa()).isEqualTo("saldo baixo");
    }

    @Test
    void aReposicaoRecusadaExplicaOMotivo() {
        try (McpSyncClient cliente = conectar("USER")) {
            McpSchema.CallToolResult resultado = chamar(cliente, "propor_reposicao", Map.of("produtoId", 17,
                    "quantidade", 1001, "justificativa", "teste", "chaveIdempotencia", "acima-do-teto"));

            assertThat(resultado.isError()).isTrue();
            assertThat(texto(resultado)).contains("entre 1 e 1000 unidades", "1001");
        }
    }

    @Test
    void aReposicaoAcimaDoSaldoMaximoDizOsNumeros() {
        Produto produto = produtoRepository.findById(16L).orElseThrow();
        int antes = produto.getQuantidadeEmEstoque();
        produto.setQuantidadeEmEstoque(Integer.MAX_VALUE);
        produtoRepository.save(produto);
        try (McpSyncClient cliente = conectar("USER")) {
            McpSchema.CallToolResult resultado = chamar(cliente, "propor_reposicao", Map.of("produtoId", 16,
                    "quantidade", 1, "justificativa", "teste", "chaveIdempotencia", "acima-do-maximo"));

            assertThat(resultado.isError()).isTrue();
            assertThat(texto(resultado)).contains("O saldo do produto ID 16 passaria do máximo", "a somar: 1");
        } finally {
            produto.setQuantidadeEmEstoque(antes);
            produtoRepository.save(produto);
        }
    }

    @Test
    void corpoGrandeOuSemTamanhoEhRecusado() {
        BodyPublisher grande = BodyPublishers.ofString(" ".repeat(64 * 1024 + 1));
        // Sem tamanho conhecido o HttpClient do JDK manda em chunks, sem Content-Length
        BodyPublisher emChunks = BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[] {'{', '}'}));

        assertThat(McpHttp.enviar(porta, "/mcp", "VIEWER", "POST", grande).statusCode()).isEqualTo(413);
        assertThat(McpHttp.enviar(porta, "/mcp", "VIEWER", "POST", emChunks).statusCode()).isEqualTo(411);
    }

    @Test
    void oStatusDasFilasEhOQueAAplicacaoUsa() {
        try (McpSyncClient cliente = conectar("ADMIN")) {
            JsonNode status = sucesso(chamar(cliente, "status_filas", Map.of()));

            assertThat(status).isEqualTo(JSON.readTree("""
                    {"brokerEmUso":"NoOp","rabbitmqEnabled":false,"kafkaEnabled":false,"sqsEnabled":false}"""));
        }
    }

    private McpSyncClient conectar(String token) {
        return conectar("Authorization", "Bearer " + token);
    }

    private McpSyncClient conectar(String header, String valor) {
        McpSyncClient cliente = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + porta)
                .endpoint("/mcp")
                .requestBuilder(HttpRequest.newBuilder().header(header, valor))
                .build()).build();
        cliente.initialize();
        return cliente;
    }

    private static McpSchema.CallToolResult chamar(McpSyncClient cliente, String tool, Map<String, Object> argumentos) {
        return cliente.callTool(new McpSchema.CallToolRequest(tool, argumentos));
    }

    private JsonNode ler(String tool, Map<String, Object> argumentos) {
        try (McpSyncClient cliente = conectar("VIEWER")) {
            return sucesso(chamar(cliente, tool, argumentos));
        }
    }

    private String erro(String tool, Map<String, Object> argumentos) {
        try (McpSyncClient cliente = conectar("VIEWER")) {
            McpSchema.CallToolResult resultado = chamar(cliente, tool, argumentos);
            assertThat(resultado.isError()).as(texto(resultado)).isTrue();
            return texto(resultado);
        }
    }

    private static JsonNode sucesso(McpSchema.CallToolResult resultado) {
        assertThat(resultado.isError()).as(texto(resultado)).isNotEqualTo(true);
        return JSON.readTree(texto(resultado));
    }

    private static void assertRecusado(McpSchema.CallToolResult resultado, String caso) {
        assertThat(resultado.isError()).as(caso).isTrue();
        assertThat(texto(resultado)).as(caso).contains("Access Denied");
    }

    private static String texto(McpSchema.CallToolResult resultado) {
        return ((McpSchema.TextContent) resultado.content().getFirst()).text();
    }

    private void garantirMovimentos(int minimo) {
        Produto produto = produtoRepository.findById(19L).orElseThrow();
        List<MovimentoEstoque> novos = new ArrayList<>();
        for (long i = movimentoEstoqueRepository.count(); i < minimo; i++) {
            novos.add(movimento(produto, TipoMovimentacao.ENTRADA, 1, LocalDateTime.now(BusinessTime.ZONE).minusHours(i)));
        }
        movimentoEstoqueRepository.saveAll(novos);
    }

    private void gravar(Produto produto, TipoMovimentacao tipo, int quantidade, LocalDateTime quando) {
        movimentoEstoqueRepository.save(movimento(produto, tipo, quantidade, quando));
    }

    private static MovimentoEstoque movimento(Produto produto, TipoMovimentacao tipo, int quantidade, LocalDateTime quando) {
        MovimentoEstoque movimento = new MovimentoEstoque();
        movimento.setProduto(produto);
        movimento.setTipoMovimentacao(tipo);
        movimento.setQuantidadeMovimentada(quantidade);
        movimento.setDataMovimento(quando);
        return movimento;
    }
}
