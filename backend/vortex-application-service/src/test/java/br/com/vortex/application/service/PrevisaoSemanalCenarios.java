package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.PrevisaoSemanalDTO;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.PrevisaoSemanal;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.repository.PrevisaoSemanalRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static br.com.vortex.application.service.ReposicaoCenarios.emParalelo;
import static br.com.vortex.application.service.ReposicaoCenarios.vezes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * As previsões semanais, da porta HTTP ao banco: o lote que volta atualiza as linhas em vez de repeti-las, e apagar um
 * produto leva as previsões dele. O UNIQUE e a exclusão em cascata vêm do Hibernate no H2 e da V6 do Flyway no
 * PostgreSQL, e o {@code validate} não confere nenhum dos dois: um banco não prova o outro.
 */
abstract class PrevisaoSemanalCenarios {

    static final int MAXIMO_DO_LOTE = 1_000;
    /** Quantas semanas {@link #lote} dá a cada modelo: com uma por item, o maior lote passaria dos 5 anos aceitos. */
    private static final int SEMANAS_POR_MODELO = 200;
    private static final String MODELO = "modelo-a";
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    /** Descrição dos produtos deste teste: isola a massa e serve para apagá-la. */
    private final String marca = "Previsao-" + UUID.randomUUID();
    /** A primeira semana que a consulta alcança: a que começou na última segunda-feira, no fuso de negócio. */
    private final LocalDate estaSemana =
            LocalDate.now(BusinessTime.ZONE).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    private final Instant agora = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired
    private RestTestClient client;
    @Autowired
    private ProdutoRepository produtoRepository;
    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;
    @Autowired
    private PrevisaoSemanalRepository previsaoSemanalRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    private Long produtoId;
    private Long outroProdutoId;

    @BeforeEach
    void doisProdutosNovos() {
        entrarComo("USER");
        produtoId = novoProduto();
        outroProdutoId = novoProduto();
    }

    final void entrarComo(String papel) {
        when(authServiceClient.validateToken(anyString())).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "previsao", "userId", "1", "roles", List.of(papel))));
    }

    @AfterEach
    void apagaAMassa() {
        jdbc.update("DELETE FROM movimento_estoque WHERE produto_id IN (SELECT id FROM produto WHERE descricao = ?)", marca);
        jdbc.update("DELETE FROM produto WHERE descricao = ?", marca);
    }

    @Test
    void aConsultaDevolveOQueOLoteGravouEmOrdemDeSemana() {
        Map<String, Object> atual = previsao(produtoId, 0, MODELO, 12.5);
        Map<String, Object> seguinte = previsao(produtoId, 1, MODELO, 0.25);
        Map<String, Object> doOutroProduto = previsao(outroProdutoId, 0, MODELO, 7.75);

        gravar(seguinte, doOutroProduto, atual);

        Map<String, Object> pagina = consultar(produtoId, 4);
        assertThat(content(pagina)).containsExactly(atual, seguinte);
        assertThat(pagina.get("page"))
                .isEqualTo(Map.of("size", 20, "number", 0, "totalElements", 2, "totalPages", 1));
        assertThat(content(consultar(outroProdutoId, 4))).containsExactly(doOutroProduto);
    }

    @Test
    void reenviarOLoteAtualizaOsValoresSemDuplicar() {
        gravar(previsao(produtoId, 0, MODELO, 10.5), previsao(produtoId, 1, MODELO, 11.5));
        List<Long> linhas = linhas();

        gravar(previsao(produtoId, 0, MODELO, 10.5), previsao(produtoId, 1, MODELO, 11.5));
        assertThat(linhas()).isEqualTo(linhas).hasSize(2);
        assertThat(quantidades(consultar(produtoId, 4))).containsExactly(10.5, 11.5);

        Map<String, Object> corrigida = previsao(produtoId, 1, MODELO, 20.5);
        corrigida.put("geradoEm", agora.minus(1, ChronoUnit.DAYS).toString());
        Map<String, Object> nova = previsao(produtoId, 2, MODELO, 30.5);
        gravar(corrigida, nova);

        assertThat(linhas()).hasSize(3).containsAll(linhas);
        assertThat(content(consultar(produtoId, 4)))
                .containsExactly(previsao(produtoId, 0, MODELO, 10.5), corrigida, nova);
    }

    /** Metade manda os itens na ordem inversa: cada lote segura linhas que o outro ainda vai pedir. */
    @RepeatedTest(5)
    void oMesmoLoteEmParaleloGravaCadaPrevisaoUmaVezSo() throws Exception {
        List<Map<String, Object>> lote = lote(20);
        List<Callable<Object>> envios = new ArrayList<>(vezes(3, () -> enviarLote(lote).getStatus()));
        envios.addAll(vezes(3, () -> enviarLote(lote.reversed()).getStatus()));

        assertThat(emParalelo(envios)).hasSize(6).containsOnly(HttpStatus.NO_CONTENT);

        assertThat(linhas()).hasSize(lote.size());
        assertThat(content(consultar(produtoId, 20))).isEqualTo(lote);
    }

    /**
     * O reenvio de toda semana, com valores novos sobre linhas que já existem: agora são os UPDATEs que se cruzam. Na
     * primeira gravação, acima, quem chega depois já lê os mesmos valores e não atualiza nada.
     */
    @RepeatedTest(5)
    void oMesmoReenvioEmParaleloAtualizaCadaPrevisaoSemDuplicar() throws Exception {
        gravar(lote(20));
        List<Long> linhas = linhas();
        List<Map<String, Object>> corrigido =
                IntStream.range(0, 20).mapToObj(semana -> previsao(produtoId, semana, "modelo-0", semana + 100.5)).toList();
        List<Callable<Object>> envios = new ArrayList<>(vezes(3, () -> enviarLote(corrigido).getStatus()));
        envios.addAll(vezes(3, () -> enviarLote(corrigido.reversed()).getStatus()));

        assertThat(emParalelo(envios)).hasSize(6).containsOnly(HttpStatus.NO_CONTENT);

        assertThat(linhas()).isEqualTo(linhas).hasSize(20);
        assertThat(content(consultar(produtoId, 20))).isEqualTo(corrigido);
    }

    /** Procurar por produtos, semanas e modelos em separado traria também o cruzamento deles: 9 linhas em vez de 3. */
    @Test
    void oLoteSoCarregaAsPrevisoesQueAtualiza() {
        gravar(IntStream.range(0, 9).mapToObj(i -> previsao(produtoId, i / 3, "modelo-" + i % 3, 10.5)).toList());
        Statistics estatisticas = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        estatisticas.setStatisticsEnabled(true);
        try {
            estatisticas.clear();

            gravar(IntStream.range(0, 3).mapToObj(i -> previsao(produtoId, i, "modelo-" + i, 20.5)).toList());

            assertThat(estatisticas.getEntityStatistics(PrevisaoSemanal.class.getName()).getLoadCount()).isEqualTo(3);
            assertThat(estatisticas.getEntityStatistics(PrevisaoSemanal.class.getName()).getUpdateCount()).isEqualTo(3);
        } finally {
            estatisticas.setStatisticsEnabled(false);
        }
        assertThat(linhas()).hasSize(9);
    }

    /** Outro modelo não substitui o primeiro: quem lê compara os dois. */
    @Test
    void cadaModeloTemASuaPrevisaoDaMesmaSemana() {
        gravar(previsao(produtoId, 0, MODELO, 10.5));
        gravar(previsao(produtoId, 0, "modelo-b", 99.5));

        assertThat(quantidades(consultar(produtoId, 1))).containsExactly(10.5, 99.5);
    }

    @Test
    void oLoteComUmProdutoQueNaoExisteNaoGravaNada() {
        long inexistente = 999_999L;

        EntityExchangeResult<Map<String, Object>> recusa =
                enviarLote(List.of(previsao(produtoId, 0, MODELO, 10.5), previsao(inexistente, 0, MODELO, 10.5)));

        assertThat(recusa.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(recusa.getResponseBody()).containsEntry("errorCode", "RESOURCE_NOT_FOUND")
                .containsEntry("message", "Produto não encontrado com id: '999999'");
        assertThat(linhas()).isEmpty();
    }

    @Test
    void oMaiorLotePassa() {
        gravar(lote(MAXIMO_DO_LOTE));

        assertThat(linhas()).hasSize(MAXIMO_DO_LOTE);
    }

    /** O PostgreSQL não guarda as duas primeiras, e a terceira é o que sobra de milissegundos lidos como segundos. */
    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource({
            "semana, +5874898-01-06, semanaNoPeriodo",
            "geradoEm, +300000-01-01T00:00:00Z, geracaoNoPeriodo",
            "geradoEm, +58960-07-24T00:00:00Z, geracaoNoPeriodo",
            "geradoEm, 1970-01-01T00:00:00Z, geracaoNoPeriodo"})
    void dataAbsurdaEhRecusadaAntesDoBanco(String campo, String data, String recusado) {
        Map<String, Object> previsao = previsaoValida();
        previsao.put(campo, data);

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0]." + recusado);
        assertThat(linhas()).isEmpty();
    }

    /** O {@code @Digits} deixaria passar este número, que o H2 recusa com um 500 e o PostgreSQL guarda errado. */
    @Test
    void numeroComExpoenteNoLimiteEhRecusadoAntesDoBanco() {
        Map<String, Object> previsao = previsaoValida();
        List.of("quantidadePrevista", "limiteInferior", "limiteSuperior")
                .forEach(campo -> previsao.put(campo, "1e2147483647"));

        assertCamposInvalidos(enviarLote(List.of(previsao)),
                "previsoes[0].quantidadePrevista", "previsoes[0].limiteInferior", "previsoes[0].limiteSuperior");
        assertThat(linhas()).isEmpty();
    }

    @Test
    void aSemanaVaiAteCincoAnosDeHoje() {
        LocalDate hoje = LocalDate.now(BusinessTime.ZONE);
        LocalDate primeira = hoje.minusYears(5).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        LocalDate ultima = hoje.plusYears(5).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));

        gravar(comData("semana", primeira), comData("semana", ultima));

        assertCamposInvalidos(enviarLote(List.of(comData("semana", primeira.minusWeeks(1)))), "previsoes[0].semanaNoPeriodo");
        assertCamposInvalidos(enviarLote(List.of(comData("semana", ultima.plusWeeks(1)))), "previsoes[0].semanaNoPeriodo");
        assertThat(linhas()).hasSize(2);
    }

    /** Um dia de folga à frente: o relógio de quem gera pode estar adiantado. */
    @Test
    void aGeracaoVaiDeCincoAnosAtrasAAmanha() {
        Instant cincoAnosAtras = ZonedDateTime.now(BusinessTime.ZONE).minusYears(5).toInstant();

        gravar(comData("geradoEm", cincoAnosAtras.plus(1, ChronoUnit.HOURS)));
        gravar(comData("geradoEm", agora.plus(23, ChronoUnit.HOURS)));

        assertCamposInvalidos(enviarLote(List.of(comData("geradoEm", cincoAnosAtras.minus(1, ChronoUnit.HOURS)))),
                "previsoes[0].geracaoNoPeriodo");
        assertCamposInvalidos(enviarLote(List.of(comData("geradoEm", agora.plus(25, ChronoUnit.HOURS)))),
                "previsoes[0].geracaoNoPeriodo");
        assertThat(linhas()).hasSize(1);
    }

    /** A janela começa na semana atual e conta as semanas pedidas: a passada e a que vem depois dela ficam de fora. */
    @Test
    void aConsultaVaiDaSemanaAtualAteOLimitePedido() {
        gravar(IntStream.of(-1, 0, 1, 51, 52).mapToObj(semana -> previsao(produtoId, semana, MODELO, semana + 1.5)).toList());

        assertThat(quantidades(consultar(produtoId, 1))).containsExactly(1.5);
        assertThat(quantidades(consultar(produtoId, 2))).containsExactly(1.5, 2.5);
        assertThat(quantidades(consultar(produtoId, 51))).containsExactly(1.5, 2.5);
        assertThat(quantidades(consultar(produtoId, 52))).containsExactly(1.5, 2.5, 52.5);
    }

    @Test
    void aConsultaEhPaginadaEOrdenavelComoAsOutrasListas() {
        gravar(lote(3));

        Map<String, Object> ultima = corpo(HttpStatus.OK,
                consulta("?produtoId={id}&semanas=3&page=1&size=2&sort=quantidadePrevista,desc", produtoId));

        assertThat(quantidades(ultima)).containsExactly(0.5);
        assertThat(ultima.get("page"))
                .isEqualTo(Map.of("size", 2, "number", 1, "totalElements", 3, "totalPages", 2));
    }

    @Test
    void produtoSoComPrevisaoEhApagadoComElas() {
        gravar(previsao(produtoId, 0, MODELO, 10.5), previsao(outroProdutoId, 0, MODELO, 10.5));

        assertThat(apagarProduto().getStatus()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(linhas()).hasSize(1);
        assertThat(content(consultar(outroProdutoId, 1))).hasSize(1);
        assertThat(corpo(HttpStatus.NOT_FOUND, apagarProduto())).containsEntry("errorCode", "RESOURCE_NOT_FOUND");
    }

    @Test
    void produtoComMovimentoContinuaEmUsoEFicaComAsPrevisoes() {
        gravar(previsao(produtoId, 0, MODELO, 10.5));
        assertThat(enviar(HttpMethod.POST, "/api/movimentos",
                Map.of("tipoMovimentacao", "ENTRADA", "quantidadeMovimentada", 1, "produtoId", produtoId)).getStatus())
                .isEqualTo(HttpStatus.CREATED);

        assertThat(corpo(HttpStatus.CONFLICT, apagarProduto())).containsEntry("errorCode", "RESOURCE_IN_USE")
                .containsEntry("message", "Não é possível excluir um produto que possui movimentos de estoque associados");

        assertThat(linhas()).hasSize(1);
    }

    /**
     * Outra pessoa apaga o produto depois da conferência. A previsão nova esbarra na chave estrangeira, e a que já existia
     * não tem mais linha para atualizar: as duas pontas têm de dizer que o produto não existe, e não responder 500.
     */
    @ParameterizedTest(name = "já tinha previsão: {0}")
    @ValueSource(booleans = {false, true})
    void produtoApagadoNoMeioDoLoteNaoEhEncontrado(boolean jaTinhaPrevisao) {
        if (jaTinhaPrevisao) {
            gravar(previsao(produtoId, 0, MODELO, 10.5));
        }
        PrevisaoSemanalRepository previsoes =
                mock(PrevisaoSemanalRepository.class, AdditionalAnswers.delegatesTo(previsaoSemanalRepository));
        doAnswer(chamada -> {
            List<PrevisaoSemanal> lidas = previsaoSemanalRepository.findBySemanaAndModeloAndProdutoIdInOrderByProdutoId(
                    estaSemana, MODELO, Set.of(produtoId));
            assertThat(lidas).hasSize(jaTinhaPrevisao ? 1 : 0);
            apagaOProdutoNoutraTransacao();
            return lidas;
        }).when(previsoes).findBySemanaAndModeloAndProdutoIdInOrderByProdutoId(any(), any(), any());
        PrevisaoSemanalService service = new PrevisaoSemanalService(previsoes, produtoRepository, transactionManager);
        List<PrevisaoSemanalDTO> lote = List.of(new PrevisaoSemanalDTO(produtoId, estaSemana, BigDecimal.TEN, BigDecimal.ONE,
                new BigDecimal("20"), MODELO, Instant.parse("2026-12-29T12:00:00Z")));

        assertThatThrownBy(() -> service.gravar(lote)).isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Produto não encontrado com id: '" + produtoId + "'");
    }

    private void apagaOProdutoNoutraTransacao() {
        TransactionTemplate outra = new TransactionTemplate(transactionManager);
        outra.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outra.executeWithoutResult(status -> produtoRepository.deleteById(produtoId));
    }

    /** Uma previsão por semana, a partir da atual, com quantidades 0,5, 1,5, 2,5... */
    final List<Map<String, Object>> lote(int previsoes) {
        return IntStream.range(0, previsoes).mapToObj(i ->
                previsao(produtoId, i % SEMANAS_POR_MODELO, "modelo-" + i / SEMANAS_POR_MODELO, i + 0.5)).toList();
    }

    /** O limite inferior sai negativo nas quantidades pequenas: o intervalo de um modelo passa do zero, a demanda não. */
    final Map<String, Object> previsao(Long produto, int semanasAFrente, String modelo, double quantidade) {
        Map<String, Object> previsao = new HashMap<>();
        previsao.put("produtoId", produto.intValue());
        previsao.put("semana", estaSemana.plusWeeks(semanasAFrente).toString());
        previsao.put("quantidadePrevista", quantidade);
        previsao.put("limiteInferior", quantidade - 2);
        previsao.put("limiteSuperior", quantidade + 3);
        previsao.put("modelo", modelo);
        previsao.put("geradoEm", agora.toString());
        return previsao;
    }

    private Map<String, Object> comData(String campo, Object data) {
        Map<String, Object> previsao = previsaoValida();
        previsao.put(campo, data.toString());
        return previsao;
    }

    final Map<String, Object> previsaoValida() {
        return previsao(produtoId, 0, MODELO, 10.5);
    }

    @SafeVarargs
    private void gravar(Map<String, Object>... previsoes) {
        gravar(List.of(previsoes));
    }

    final void gravar(List<Map<String, Object>> previsoes) {
        corpo(HttpStatus.NO_CONTENT, enviarLote(previsoes));
    }

    final EntityExchangeResult<Map<String, Object>> enviarLote(List<Map<String, Object>> previsoes) {
        return enviar(HttpMethod.POST, "/api/previsoes/lote", Map.of("previsoes", previsoes));
    }

    final EntityExchangeResult<Map<String, Object>> enviar(HttpMethod metodo, String caminho, Object corpo) {
        return client.method(metodo).uri(caminho).contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth("token")).body(corpo).exchange().returnResult(JSON_OBJECT);
    }

    private Map<String, Object> consultar(Long produto, int semanas) {
        return corpo(HttpStatus.OK, consulta("?produtoId={id}&semanas={semanas}", produto, semanas));
    }

    final EntityExchangeResult<Map<String, Object>> consulta(String parametros, Object... valores) {
        return client.get().uri("/api/previsoes" + parametros, valores)
                .headers(headers -> headers.setBearerAuth("token")).exchange().returnResult(JSON_OBJECT);
    }

    private EntityExchangeResult<Map<String, Object>> apagarProduto() {
        return client.delete().uri("/api/produtos/{id}", produtoId)
                .headers(headers -> headers.setBearerAuth("token")).exchange().returnResult(JSON_OBJECT);
    }

    static Map<String, Object> corpo(HttpStatus esperado, EntityExchangeResult<Map<String, Object>> resposta) {
        assertThat(resposta.getStatus()).as("%s", resposta.getResponseBody()).isEqualTo(esperado);
        return resposta.getResponseBody();
    }

    static void assertCamposInvalidos(EntityExchangeResult<Map<String, Object>> resposta, String... campos) {
        Map<String, Object> corpo = corpo(HttpStatus.BAD_REQUEST, resposta);
        assertThat(corpo).containsEntry("errorCode", "VALIDATION_ERROR");
        assertThat(((Map<?, ?>) corpo.get("errors")).keySet()).extracting(String::valueOf).containsExactlyInAnyOrder(campos);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> content(Map<String, Object> pagina) {
        return (List<Map<String, Object>>) pagina.get("content");
    }

    private static List<Object> quantidades(Map<String, Object> pagina) {
        return content(pagina).stream().map(previsao -> previsao.get("quantidadePrevista")).toList();
    }

    /** Os ids das previsões da massa deste teste, em ordem. */
    final List<Long> linhas() {
        return jdbc.queryForList("SELECT id FROM previsao_semanal WHERE produto_id IN"
                + " (SELECT id FROM produto WHERE descricao = ?) ORDER BY id", Long.class, marca);
    }

    private Long novoProduto() {
        Produto produto = new Produto();
        produto.setDescricao(marca);
        produto.setValorFornecedor(BigDecimal.TEN);
        produto.setTipoProduto(tipoProdutoRepository.findById(1L).orElseThrow());
        return produtoRepository.save(produto).getId();
    }
}
