package br.com.vortex.application.controller;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.exception.ResourceAlreadyExistsException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import br.com.vortex.application.service.AuthServiceClient;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.TipoProdutoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataIntegrityViolationException;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * O que o banco recusa ao criar ou alterar volta como erro de quem chamou, com o motivo, e não como 500: nome de tipo
 * que já existe é 409, texto, preço ou saldo que não cabe na coluna é 400, e tipo que sumiu no meio é 404.
 *
 * <p>As corridas não dependem de relógio: o serviço recebe o repositório de verdade atrás de um mock que, na hora da
 * pergunta, responde com o passado ou apaga o tipo noutra transação. Os cenários são os mesmos no H2 e no PostgreSQL,
 * porque a restrição e o código do erro são de cada banco.
 */
abstract class EscritaRecusadaCenarios {

    private static final int COLUNA = 255;
    private static final int SALDO = 10;
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    /** Começo de cada nome e descrição deste teste: isola a massa e serve para apagá-la. */
    private final String marca = "Recusa-" + UUID.randomUUID();

    @Autowired
    private RestTestClient client;

    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;

    @Autowired
    private ProdutoRepository produtoRepository;

    @Autowired
    private MovimentoEstoqueRepository movimentoRepository;

    @Autowired
    private ProdutoService produtoService;

    @Autowired
    private MovimentoEstoqueService movimentoService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private AuthServiceClient authServiceClient;

    private Long tipoId;
    private Long outroTipoId;
    private Long produtoId;

    @BeforeEach
    void doisTiposEUmProdutoDoPrimeiro() {
        when(authServiceClient.validateToken(anyString())).thenReturn(CompletableFuture.completedFuture(
                Map.of("valid", true, "username", "recusa", "userId", "1", "roles", List.of("USER"))));

        tipoId = novoTipo(marca).getId();
        outroTipoId = novoTipo(marca + " outro").getId();

        produtoId = novoProduto(marca, SALDO);
    }

    @AfterEach
    void apagaAMassa() {
        jdbc.update("DELETE FROM movimento_estoque WHERE produto_id IN (SELECT id FROM produto WHERE descricao LIKE ?)",
                marca + "%");
        jdbc.update("DELETE FROM produto WHERE descricao LIKE ?", marca + "%");
        jdbc.update("DELETE FROM tipo_produto WHERE nome LIKE ?", marca + "%");
    }

    @Test
    void criarTipoComNomeQueJaExisteEhConflito() {
        assertNomeRepetido(send(HttpMethod.POST, "/api/tipos-produto", Map.of("nome", marca)));

        assertEquals(1, tiposComNome(marca));
    }

    @Test
    void renomearTipoParaUmNomeQueJaExisteEhConflito() {
        assertNomeRepetido(send(HttpMethod.PUT, "/api/tipos-produto/" + outroTipoId, Map.of("nome", marca)));

        assertEquals(marca + " outro", tipoProdutoRepository.findById(outroTipoId).orElseThrow().getNome());
    }

    @Test
    void salvarTipoComOProprioNomeFunciona() {
        assertEquals(HttpStatus.OK, send(HttpMethod.PUT, "/api/tipos-produto/" + tipoId, Map.of("nome", marca)).getStatus());
    }

    @Test
    void tipoGravadoDepoisDaPerguntaTambemEhConflito() {
        TipoProdutoRepository pergunta = repositorioDeTipos();
        doReturn(false).when(pergunta).existsByNome(anyString());
        doReturn(false).when(pergunta).existsByNomeAndIdNot(anyString(), anyLong());
        TipoProdutoService service = new TipoProdutoService(pergunta, produtoRepository);
        TipoProdutoDTO repetido = new TipoProdutoDTO(null, marca);

        assertThrows(ResourceAlreadyExistsException.class, () -> naTransacao(() -> service.criar(repetido)));
        assertThrows(ResourceAlreadyExistsException.class, () -> naTransacao(() -> service.atualizar(outroTipoId, repetido)));
    }

    @Test
    void tipoApagadoNoMeioDaEdicaoNaoEhEncontrado() {
        TipoProdutoRepository pergunta = repositorioDeTipos();
        doAnswer(chamada -> {
            apagaTipoNoutraTransacao(outroTipoId);
            return false;
        }).when(pergunta).existsByNomeAndIdNot(anyString(), anyLong());
        TipoProdutoService service = new TipoProdutoService(pergunta, produtoRepository);
        TipoProdutoDTO novoNome = new TipoProdutoDTO(null, marca + " renomeado");

        assertThrows(ResourceNotFoundException.class, () -> naTransacao(() -> service.atualizar(outroTipoId, novoNome)));
    }

    @Test
    void textoDoTamanhoDaColunaPassaEUmCaractereAMaisEhRecusado() {
        String cabe = marca + "x".repeat(COLUNA - marca.length());
        String naoCabe = cabe + "x";

        assertEquals(HttpStatus.CREATED, send(HttpMethod.POST, "/api/tipos-produto", Map.of("nome", cabe)).getStatus());
        assertEquals(HttpStatus.CREATED, send(HttpMethod.POST, "/api/produtos", produto(cabe, tipoId)).getStatus());

        assertCampoInvalido("nome", send(HttpMethod.POST, "/api/tipos-produto", Map.of("nome", naoCabe)));
        assertCampoInvalido("nome", send(HttpMethod.PUT, "/api/tipos-produto/" + tipoId, Map.of("nome", naoCabe)));
        assertCampoInvalido("descricao", send(HttpMethod.POST, "/api/produtos", produto(naoCabe, tipoId)));
        assertCampoInvalido("descricao", send(HttpMethod.PUT, "/api/produtos/" + produtoId, produto(naoCabe, tipoId)));
    }

    /** O PostgreSQL não guarda o caractere nulo, e o H2 guardaria: a API recusa antes, igual nos dois. */
    @Test
    void textoComCaractereNuloEhRecusado() {
        String comNulo = marca + "\0fim";

        assertCampoInvalido("nome", send(HttpMethod.POST, "/api/tipos-produto", Map.of("nome", comNulo)));
        assertCampoInvalido("nome", send(HttpMethod.PUT, "/api/tipos-produto/" + tipoId, Map.of("nome", comNulo)));
        assertCampoInvalido("descricao", send(HttpMethod.POST, "/api/produtos", produto(comNulo, tipoId)));
        assertCampoInvalido("descricao", send(HttpMethod.PUT, "/api/produtos/" + produtoId, produto(comNulo, tipoId)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/produtos", "/api/movimentos"})
    void buscaComCaractereNuloEhRecusada(String lista) {
        assertRecusa("INVALID_PARAMETER", "O parâmetro 'q' não pode ter o caractere nulo",
                sendWithoutBody(HttpMethod.GET, lista + "?q={q}", marca + "\0"));
    }

    /**
     * O saldo é um INTEGER, e somar além do máximo dele dava a volta na conta: criar a entrada respondia 500, e desfazer
     * ou trocar um movimento era recusado dizendo que a entrada já tinha sido usada.
     */
    @Test
    void movimentoQuePassariaDoMaximoDoSaldoEhRecusado() {
        Object saidaId = saldoNoMaximoComUmaSaidaDeCinco();
        Object entradaId = jdbc.queryForObject("SELECT id FROM movimento_estoque WHERE produto_id = ? AND quantidade_movimentada = 10",
                Long.class, produtoId);

        assertSaldoAcimaDoMaximo(1, send(HttpMethod.POST, "/api/movimentos", movimento("ENTRADA", 1)));
        assertSaldoAcimaDoMaximo(5, sendWithoutBody(HttpMethod.DELETE, "/api/movimentos/{id}", saidaId));
        // A edição soma as duas pontas, e a mensagem mostra o saldo que existe, não o do meio da conta
        assertSaldoAcimaDoMaximo(6, send(HttpMethod.PUT, "/api/movimentos/" + saidaId, movimento("ENTRADA", 1)));
        assertSaldoAcimaDoMaximo(1, send(HttpMethod.PUT, "/api/movimentos/" + entradaId, movimento("ENTRADA", 11)));

        assertEquals(Integer.MAX_VALUE, saldo());
    }

    /** No mesmo produto só o resultado conta: o estorno sozinho passaria do máximo, mas a saída nova desconta. */
    @Test
    void trocarUmaSaidaPorOutraComOSaldoNoMaximoFunciona() {
        String saida = "/api/movimentos/" + saldoNoMaximoComUmaSaidaDeCinco();

        assertEquals(HttpStatus.OK, send(HttpMethod.PUT, saida, movimento("SAIDA", 5)).getStatus());
        assertEquals(Integer.MAX_VALUE, saldo());
        assertEquals(HttpStatus.OK, send(HttpMethod.PUT, saida, movimento("SAIDA", 8)).getStatus());
        assertEquals(Integer.MAX_VALUE - 3, saldo());
    }

    @Test
    void levarOMovimentoParaUmProdutoNoMaximoNaoMexeEmNenhumDosDois() {
        Object entradaId = send(HttpMethod.POST, "/api/movimentos", movimento("ENTRADA", 3)).getResponseBody().get("id");
        Long origem = produtoId;
        produtoId = novoProduto(marca + " cheio", Integer.MAX_VALUE);

        assertSaldoAcimaDoMaximo(3, send(HttpMethod.PUT, "/api/movimentos/" + entradaId, movimento("ENTRADA", 3)));

        assertEquals(Integer.MAX_VALUE, saldo());
        produtoId = origem;
        assertEquals(SALDO + 3, saldo());
    }

    /** A coluna guarda 2 casas: 0,001 viraria 0,00, e cada movimento desse produto passaria a falhar. */
    @ParameterizedTest
    @ValueSource(strings = {"0.001", "10.505", "1e40"})
    void precoQueNaoCabeNaColunaEhRecusado(BigDecimal preco) {
        ProdutoDTO recusado = dto(marca, tipoId);
        recusado.setValorFornecedor(preco);

        assertCampoInvalido("valorFornecedor", send(HttpMethod.POST, "/api/produtos", recusado));
        assertCampoInvalido("valorFornecedor", send(HttpMethod.PUT, "/api/produtos/" + produtoId, recusado));
    }

    @Test
    void editarProdutoSemAQuantidadeMantemOSaldo() {
        EntityExchangeResult<Map<String, Object>> semQuantidade =
                send(HttpMethod.PUT, "/api/produtos/" + produtoId, produto(marca + " editado", tipoId));

        assertEquals(HttpStatus.OK, semQuantidade.getStatus(), () -> "" + semQuantidade.getResponseBody());
        assertEquals(SALDO, semQuantidade.getResponseBody().get("quantidadeEmEstoque"));
        assertEquals(marca + " editado", semQuantidade.getResponseBody().get("descricao"));
        assertEquals(SALDO, saldo());
    }

    @Test
    void editarProdutoComAQuantidadeGravaAInformada() {
        ProdutoDTO comQuantidade = dto(marca, tipoId);
        comQuantidade.setQuantidadeEmEstoque(3);

        assertEquals(HttpStatus.OK, send(HttpMethod.PUT, "/api/produtos/" + produtoId, comQuantidade).getStatus());
        assertEquals(3, saldo());
    }

    /**
     * O Hibernate grava todas as colunas, inclusive o saldo que leu. Sem travar o produto na leitura, a edição da
     * descrição devolveria o saldo antigo e apagaria a entrada que chegou no meio.
     */
    @RepeatedTest(5)
    void editarSemAQuantidadeNaoApagaMovimentoSimultaneo() throws Exception {
        int entradas = 4;
        List<Callable<Object>> acoes = new ArrayList<>();
        for (int i = 0; i < entradas; i++) {
            ProdutoDTO edicao = dto(marca + " " + i, tipoId);
            acoes.add(() -> produtoService.atualizar(produtoId, edicao));
            acoes.add(() -> movimentoService.criarNaHora(entradaDeUmaUnidade(), "recusa"));
        }

        emParalelo(acoes);

        assertEquals(SALDO + entradas, saldo());
    }

    @Test
    void tipoApagadoNoMeioDaCriacaoDoProdutoNaoEhEncontrado() {
        ProdutoService service = servicoQueLeOTipoAntesDeOutraPessoaApagar();
        ProdutoDTO doOutroTipo = dto(marca + " novo", outroTipoId);

        assertThrows(ResourceNotFoundException.class, () -> naTransacao(() -> service.criar(doOutroTipo)));
    }

    @Test
    void tipoApagadoNoMeioDaEdicaoDoProdutoNaoEhEncontrado() {
        ProdutoService service = servicoQueLeOTipoAntesDeOutraPessoaApagar();
        ProdutoDTO doOutroTipo = dto(marca, outroTipoId);

        assertThrows(ResourceNotFoundException.class, () -> naTransacao(() -> service.atualizar(produtoId, doOutroTipo)));

        assertEquals(tipoId, produtoRepository.findById(produtoId).orElseThrow().getTipoProduto().getId());
    }

    /** Direto no serviço, sem a validação do controller: a recusa do banco sobe como veio, e não como tipo que sumiu. */
    @Test
    void valorQueNaoCabeNaColunaNaoGanhaOutroNome() {
        ProdutoDTO caroDemais = dto(marca + " caro", tipoId);
        caroDemais.setValorFornecedor(BigDecimal.TEN.pow(40));

        assertThrows(DataIntegrityViolationException.class, () -> produtoService.criar(caroDemais));
    }

    private void assertNomeRepetido(EntityExchangeResult<Map<String, Object>> response) {
        assertEquals(HttpStatus.CONFLICT, response.getStatus(), () -> "" + response.getResponseBody());
        assertEquals("RESOURCE_ALREADY_EXISTS", response.getResponseBody().get("errorCode"));
        assertEquals("Já existe um tipo de produto com o nome '" + marca + "'", response.getResponseBody().get("message"));
    }

    private void assertSaldoAcimaDoMaximo(int soma, EntityExchangeResult<Map<String, Object>> response) {
        assertRecusa("SALDO_ACIMA_DO_MAXIMO", "O saldo do produto ID " + produtoId
                + " passaria do máximo. Em estoque: 2147483647, a somar: " + soma + ", máximo: 2147483647", response);
    }

    private static void assertRecusa(String errorCode, String message, EntityExchangeResult<Map<String, Object>> response) {
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatus(), () -> "" + response.getResponseBody());
        assertEquals(errorCode, response.getResponseBody().get("errorCode"));
        assertEquals(message, response.getResponseBody().get("message"));
    }

    private static void assertCampoInvalido(String campo, EntityExchangeResult<Map<String, Object>> response) {
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatus(), () -> "" + response.getResponseBody());
        assertEquals("VALIDATION_ERROR", response.getResponseBody().get("errorCode"));
        assertEquals(List.of(campo), List.copyOf(((Map<?, ?>) response.getResponseBody().get("errors")).keySet()));
    }

    private TipoProduto novoTipo(String nome) {
        TipoProduto tipo = new TipoProduto();
        tipo.setNome(nome);
        return tipoProdutoRepository.save(tipo);
    }

    /** O repositório de verdade atrás de um mock: só o que o teste redefinir muda de resposta. */
    private TipoProdutoRepository repositorioDeTipos() {
        return mock(TipoProdutoRepository.class, AdditionalAnswers.delegatesTo(tipoProdutoRepository));
    }

    private ProdutoService servicoQueLeOTipoAntesDeOutraPessoaApagar() {
        TipoProdutoRepository tipos = repositorioDeTipos();
        doAnswer(chamada -> {
            Optional<TipoProduto> aindaExiste = tipoProdutoRepository.findById(outroTipoId);
            apagaTipoNoutraTransacao(outroTipoId);
            return aindaExiste;
        }).when(tipos).findById(outroTipoId);
        return new ProdutoService(produtoRepository, tipos, movimentoRepository);
    }

    /** Um tipo que outra pessoa apaga, com a transação dela confirmada por inteiro enquanto a do teste está no meio. */
    private void apagaTipoNoutraTransacao(Long id) {
        TransactionTemplate outra = new TransactionTemplate(transactionManager);
        outra.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outra.executeWithoutResult(status -> tipoProdutoRepository.deleteById(id));
    }

    /** O serviço criado aqui não passa pelo proxy do Spring: a transação que o {@code @Transactional} abriria vem de fora. */
    private void naTransacao(Runnable gravacao) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> gravacao.run());
    }

    private static Map<String, Object> produto(String descricao, Long tipoProdutoId) {
        return Map.of("descricao", descricao, "valorFornecedor", 10.5, "tipoProdutoId", tipoProdutoId);
    }

    private static ProdutoDTO dto(String descricao, Long tipoProdutoId) {
        return new ProdutoDTO(null, descricao, new BigDecimal("10.50"), null, tipoProdutoId);
    }

    private Long novoProduto(String descricao, int saldo) {
        Produto produto = new Produto();
        produto.setDescricao(descricao);
        produto.setValorFornecedor(new BigDecimal("10.00"));
        produto.setQuantidadeEmEstoque(saldo);
        produto.setTipoProduto(tipoProdutoRepository.findById(tipoId).orElseThrow());
        return produtoRepository.save(produto).getId();
    }

    /** Uma saída de 5 e uma entrada de 10 que deixa o saldo exatamente no máximo. Devolve o id da saída. */
    private Object saldoNoMaximoComUmaSaidaDeCinco() {
        jdbc.update("UPDATE produto SET quantidade_em_estoque = ? WHERE id = ?", Integer.MAX_VALUE - 5, produtoId);
        Object saidaId = send(HttpMethod.POST, "/api/movimentos", movimento("SAIDA", 5)).getResponseBody().get("id");
        assertEquals(HttpStatus.CREATED, send(HttpMethod.POST, "/api/movimentos", movimento("ENTRADA", 10)).getStatus());
        assertEquals(Integer.MAX_VALUE, saldo());
        return saidaId;
    }

    private Map<String, Object> movimento(String tipo, int quantidade) {
        return Map.of("tipoMovimentacao", tipo, "quantidadeMovimentada", quantidade, "produtoId", produtoId);
    }

    private MovimentoEstoqueDTO entradaDeUmaUnidade() {
        MovimentoEstoqueDTO entrada = new MovimentoEstoqueDTO();
        entrada.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        entrada.setProdutoId(produtoId);
        entrada.setQuantidadeMovimentada(1);
        return entrada;
    }

    private int saldo() {
        return produtoRepository.findById(produtoId).orElseThrow().getQuantidadeEmEstoque();
    }

    private int tiposComNome(String nome) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tipo_produto WHERE nome = ?", Integer.class, nome);
    }

    /** Todas largam juntas; a falha de qualquer uma reprova o teste. */
    private static void emParalelo(List<Callable<Object>> acoes) throws Exception {
        CyclicBarrier largada = new CyclicBarrier(acoes.size());
        try (ExecutorService executor = Executors.newFixedThreadPool(acoes.size())) {
            List<Future<Object>> futuros = new ArrayList<>();
            for (Callable<Object> acao : acoes) {
                futuros.add(executor.submit(() -> {
                    largada.await();
                    return acao.call();
                }));
            }
            for (Future<Object> futuro : futuros) {
                futuro.get();
            }
        }
    }

    private EntityExchangeResult<Map<String, Object>> sendWithoutBody(HttpMethod method, String path, Object variable) {
        return client.method(method).uri(path, variable)
                .headers(headers -> headers.setBearerAuth("token")).exchange().returnResult(JSON_OBJECT);
    }

    private EntityExchangeResult<Map<String, Object>> send(HttpMethod method, String path, Object body) {
        return client.method(method).uri(path).contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth("token")).body(body).exchange().returnResult(JSON_OBJECT);
    }
}
