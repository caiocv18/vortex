package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.exception.ChaveIdempotenciaRecusadaException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.MovimentoIdempotenteRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static br.com.vortex.application.model.enums.TipoMovimentacao.ENTRADA;
import static br.com.vortex.application.model.enums.TipoMovimentacao.SAIDA;
import static br.com.vortex.application.service.ReposicaoCenarios.emParalelo;
import static br.com.vortex.application.service.ReposicaoCenarios.vezes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * POST de movimento com {@code Idempotency-Key}, da porta HTTP ao banco: a chave repetida devolve o mesmo movimento, sem
 * mexer no saldo nem publicar outro evento. Quem barra a repetição simultânea é o UNIQUE, então os cenários rodam no H2 e
 * no PostgreSQL: um banco não prova o outro. O token é o nome do usuário, e o broker é simulado e disponível.
 */
abstract class MovimentoIdempotenteCenarios {

    private static final String ALICE = "alice";
    private static final String BRUNO = "bruno";
    private static final int SALDO_INICIAL = 100;
    /** Tamanho da coluna {@code operation_id}, onde o consumidor marca cada mensagem. */
    private static final int OPERATION_ID = 36;
    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {
    };

    /** Descrição dos produtos deste teste: isola a massa e serve para apagá-la. */
    private final String marca = "Idempotente-" + UUID.randomUUID();
    private final String chave = UUID.randomUUID().toString();

    @Autowired
    private RestTestClient client;
    @Autowired
    private MovimentoEstoqueRepository movimentoEstoqueRepository;
    @Autowired
    private ProdutoRepository produtoRepository;
    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;
    @Autowired
    private MovimentoIdempotenteRepository movimentoIdempotenteRepository;
    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;
    @Autowired
    private ProdutoService produtoService;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private AuthServiceClient authServiceClient;
    @MockitoBean
    private MessageBrokerService messageBrokerService;

    private final SqsProducerService fila = mock(SqsProducerService.class);
    private Long produtoId;
    private Long outroProdutoId;

    @BeforeEach
    void doisProdutosNovos() {
        when(authServiceClient.validateToken(anyString())).thenAnswer(chamada -> CompletableFuture.completedFuture(
                Map.of("valid", true, "username", chamada.getArgument(0), "userId", "1", "roles", List.of("USER"))));
        when(messageBrokerService.isAvailable()).thenReturn(true);
        produtoId = novoProduto();
        outroProdutoId = novoProduto();
    }

    @AfterEach
    void apagaAMassa() {
        jdbc.update("DELETE FROM movimento_idempotente WHERE produto_id IN (SELECT id FROM produto WHERE descricao = ?)", marca);
        jdbc.update("DELETE FROM movimento_estoque WHERE produto_id IN (SELECT id FROM produto WHERE descricao = ?)", marca);
        jdbc.update("DELETE FROM produto WHERE descricao = ?", marca);
    }

    @ParameterizedTest
    @CsvSource({"ENTRADA, 107", "SAIDA, 93"})
    void repetirAChaveDevolveOMesmoMovimentoSemSomarNemPublicarDeNovo(TipoMovimentacao tipo, int saldoFinal) {
        Resposta primeira = postar(ALICE, chave, produtoId, tipo, 7);
        Resposta segunda = postar(ALICE, chave, produtoId, tipo, 7);

        assertThat(primeira.status()).isEqualTo(HttpStatus.CREATED);
        assertThat(segunda).isEqualTo(primeira);
        assertThat(movimentos(produtoId)).hasSize(1);
        assertThat(saldo(produtoId)).isEqualTo(saldoFinal);
        assertPublicacoes(1, ALICE);
    }

    @RepeatedTest(5)
    void aMesmaChaveEmParaleloGravaUmMovimentoSo() throws Exception {
        List<Object> respostas = emParalelo(vezes(6, () -> postar(ALICE, chave, produtoId, SAIDA, 7)));

        assertThat(respostas).hasSize(6).containsOnly(respostas.getFirst());
        assertThat(((Resposta) respostas.getFirst()).status()).isEqualTo(HttpStatus.CREATED);
        assertThat(movimentos(produtoId)).hasSize(1);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL - 7);
        assertPublicacoes(1, ALICE);
    }

    /** Cada produto tem a sua trava de linha, então aqui só o UNIQUE segura. */
    @RepeatedTest(5)
    void aMesmaChaveEmProdutosDiferentesEmParaleloGravaUmSo() throws Exception {
        List<Object> respostas = emParalelo(List.of(
                () -> postar(ALICE, chave, produtoId, ENTRADA, 7), () -> postar(ALICE, chave, outroProdutoId, ENTRADA, 7)));

        assertThat(respostas).extracting(r -> ((Resposta) r).status())
                .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
        assertThat(saldo(produtoId) + saldo(outroProdutoId)).isEqualTo(2 * SALDO_INICIAL + 7);
        assertPublicacoes(1, ALICE);
    }

    @Test
    void outraPessoaComAMesmaChaveGravaOProprioMovimento() {
        Resposta daAlice = postar(ALICE, chave, produtoId, ENTRADA, 7);
        Resposta doBruno = postar(BRUNO, chave, produtoId, ENTRADA, 7);

        assertThat(doBruno.status()).isEqualTo(HttpStatus.CREATED);
        assertThat(doBruno.id()).isNotEqualTo(daAlice.id());
        assertThat(movimentos(produtoId)).hasSize(2);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 14);
        assertPublicacoes(1, ALICE);
        assertPublicacoes(1, BRUNO);
    }

    /** Quem não manda a chave continua como antes: dois pedidos iguais são dois movimentos. */
    @Test
    void semAChaveDoisPedidosIguaisSaoDoisMovimentos() {
        postar(ALICE, null, produtoId, ENTRADA, 7);
        postar(ALICE, null, produtoId, ENTRADA, 7);

        assertThat(movimentos(produtoId)).hasSize(2);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 14);
        assertPublicacoes(2, ALICE);
    }

    @ParameterizedTest(name = "outro produto: {0}, {1} de {2}")
    @CsvSource({"true, ENTRADA, 7", "false, SAIDA, 7", "false, ENTRADA, 8"})
    void aMesmaChaveComOutroConteudoEhConflito(boolean outroProduto, TipoMovimentacao tipo, int quantidade) {
        postar(ALICE, chave, produtoId, ENTRADA, 7);

        Resposta outra = postar(ALICE, chave, outroProduto ? outroProdutoId : produtoId, tipo, quantidade);

        assertConflito(outra, "Este pedido já tinha sido feito com outros dados: ENTRADA de 7 unidades do produto " + produtoId
                + ". Nada foi gravado agora; para outro movimento, comece um pedido novo, com outra Idempotency-Key.");
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 7);
        assertThat(saldo(outroProdutoId)).isEqualTo(SALDO_INICIAL);
        assertPublicacoes(1, ALICE);
    }

    @Test
    void oMovimentoQueUmaPessoaExcluiuNaoVolta() {
        Object movimentoId = postar(ALICE, chave, produtoId, ENTRADA, 7).id();
        assertThat(enviar(HttpMethod.DELETE, movimentoId, null)).isEqualTo(HttpStatus.NO_CONTENT);

        Resposta repetida = postar(ALICE, chave, produtoId, ENTRADA, 7);

        assertConflito(repetida, "O movimento " + movimentoId + ", que este pedido gravou, foi excluído depois. Nada foi "
                + "gravado agora; para gravar de novo, comece um pedido novo, com outra Idempotency-Key.");
        assertThat(movimentos(produtoId)).isEmpty();
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL);
    }

    /** O pedido é comparado com o que veio com a chave, e não com o movimento, que uma edição pode ter mudado. */
    @Test
    void aRepeticaoDepoisDeUmaEdicaoDevolveOMovimentoComoEstaAgora() {
        Resposta criado = postar(ALICE, chave, produtoId, ENTRADA, 7);
        assertThat(enviar(HttpMethod.PUT, criado.id(), pedido(produtoId, ENTRADA, 9))).isEqualTo(HttpStatus.OK);

        Resposta repetida = postar(ALICE, chave, produtoId, ENTRADA, 7);

        assertThat(repetida.status()).isEqualTo(HttpStatus.CREATED);
        assertThat(repetida.id()).isEqualTo(criado.id());
        assertThat(repetida.corpo()).containsEntry("quantidadeMovimentada", 9);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 9);
    }

    @Test
    void oPedidoRecusadoNaoGastaAChave() {
        assertThat(postar(ALICE, chave, produtoId, SAIDA, SALDO_INICIAL + 1).corpo())
                .containsEntry("errorCode", "ESTOQUE_INSUFICIENTE");
        assertThat(postar(ALICE, chave, 999_999L, ENTRADA, 7).status()).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(postar(ALICE, chave, produtoId, SAIDA, SALDO_INICIAL).status()).isEqualTo(HttpStatus.CREATED);

        assertThat(saldo(produtoId)).isZero();
        assertPublicacoes(1, ALICE);
    }

    @Test
    void aMesmaChaveEmMaiusculasEhAMesma() {
        Resposta primeira = postar(ALICE, chave, produtoId, ENTRADA, 7);

        assertThat(postar(ALICE, chave.toUpperCase(Locale.ROOT), produtoId, ENTRADA, 7)).isEqualTo(primeira);
        assertThat(movimentos(produtoId)).hasSize(1);
    }

    /** O {@code UUID.fromString} aceitaria os dois últimos, e chaves diferentes virariam a mesma. */
    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "0b1f3c5e-7d92-4a68-8e04-2f6a9c1d3b57-1", "1-1-1-1-1", "0000b1f3c5e-7d92-4a68-8e04-2f6a9c1d3b"})
    void aChaveQueNaoEhUmUuidEhRecusada(String malformada) {
        Resposta recusa = postar(ALICE, malformada, produtoId, ENTRADA, 7);

        assertThat(recusa.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(recusa.corpo()).containsEntry("errorCode", "INVALID_PARAMETER")
                .containsEntry("message", "O cabeçalho 'Idempotency-Key' deve ser um UUID");
        assertThat(movimentos(produtoId)).isEmpty();
        assertPublicacoes(0, ALICE);
    }

    /** Só a primeira vai para a fila. A repetição responde igual, e outro conteúdo é recusado em vez de se perder lá. */
    @Test
    void noModoAssincronoARepeticaoNaoMandaOutraMensagem() {
        MovimentoIdempotenteService assincrono = servicoAssincrono();
        UUID uuid = UUID.fromString(chave);

        MovimentoEstoqueDTO primeira = assincrono.criar(dto(7), ALICE, uuid);
        MovimentoEstoqueDTO segunda = assincrono.criar(dto(7), ALICE, uuid);

        assertThat(primeira.getId()).isNull();
        assertThat(primeira.getProdutoDescricao()).isEqualTo(marca);
        assertThat(segunda).isEqualTo(primeira);
        MovimentoEstoqueDTO outroConteudo = dto(8);
        assertThatThrownBy(() -> assincrono.criar(outroConteudo, ALICE, uuid))
                .isInstanceOf(ChaveIdempotenciaRecusadaException.class);
        assertThat(mensagensEnviadas(1)).extracting(MovimentoEstoqueMessageDTO::getQuantidadeMovimentada).containsExactly(7);
    }

    /** A mensagem sai antes do commit. Se ele falhar, a nova tentativa manda outra, que o consumidor tem de reconhecer. */
    @Test
    void noModoAssincronoATentativaDepoisDeUmaFalhaLevaOMesmoOperationId() {
        MovimentoIdempotenteService assincrono = servicoAssincrono();
        UUID uuid = UUID.fromString(chave);
        pedirSemCommit(assincrono, dto(7), uuid);
        assincrono.criar(dto(7), ALICE, uuid);
        assincrono.criar(dto(7), BRUNO, uuid);

        List<MovimentoEstoqueMessageDTO> mensagens = mensagensEnviadas(3);
        mensagens.forEach(this::entregar);

        assertThat(mensagens).extracting(MovimentoEstoqueMessageDTO::getOperationId)
                .allSatisfy(id -> assertThat(id).hasSize(OPERATION_ID));
        assertThat(mensagens.get(1).getOperationId()).isEqualTo(mensagens.getFirst().getOperationId());
        assertThat(movimentos(produtoId)).hasSize(2);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 14);
        assertPublicacoes(1, ALICE);
        assertPublicacoes(1, BRUNO);
    }

    /**
     * O registro da chave some com a transação, então aqui não há 409: o segundo pedido é aceito. Com o mesmo id da
     * primeira mensagem, o consumidor gravaria só a que chegasse antes, e a outra sumiria.
     */
    @ParameterizedTest(name = "outro produto: {0}, {1} de {2}")
    @CsvSource({"true, ENTRADA, 7", "false, SAIDA, 7", "false, ENTRADA, 8"})
    void noModoAssincronoOutroConteudoDepoisDeUmaFalhaNaoSePerde(boolean outroProduto, TipoMovimentacao tipo, int quantidade) {
        MovimentoIdempotenteService assincrono = servicoAssincrono();
        UUID uuid = UUID.fromString(chave);
        Long produto = outroProduto ? outroProdutoId : produtoId;
        pedirSemCommit(assincrono, dto(7), uuid);
        assincrono.criar(dto(produto, tipo, quantidade), ALICE, uuid);

        mensagensEnviadas(2).forEach(this::entregar);

        List<MovimentoEstoque> gravados = new ArrayList<>(movimentos(produtoId));
        gravados.addAll(movimentos(outroProdutoId));
        assertThat(gravados)
                .extracting(m -> m.getProduto().getId(), MovimentoEstoque::getTipoMovimentacao,
                        MovimentoEstoque::getQuantidadeMovimentada)
                .containsExactlyInAnyOrder(tuple(produtoId, ENTRADA, 7), tuple(produto, tipo, quantidade));
        assertPublicacoes(2, ALICE);
    }

    /** A mensagem sai e a transação do pedido é desfeita, como num commit que falha: o registro da chave some com ela. */
    private void pedirSemCommit(MovimentoIdempotenteService assincrono, MovimentoEstoqueDTO pedido, UUID uuid) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assincrono.criar(pedido, ALICE, uuid);
            status.setRollbackOnly();
        });
    }

    private MovimentoIdempotenteService servicoAssincrono() {
        MovimentoEstoqueService movimentos = new MovimentoEstoqueService(movimentoEstoqueRepository, produtoRepository,
                new StaticListableBeanFactory(Map.of("fila", fila)).getBeanProvider(SqsProducerService.class),
                messageBrokerService, true);
        return new MovimentoIdempotenteService(movimentoIdempotenteRepository, movimentos, produtoService, transactionManager);
    }

    private List<MovimentoEstoqueMessageDTO> mensagensEnviadas(int quantas) {
        ArgumentCaptor<MovimentoEstoqueMessageDTO> mensagens = ArgumentCaptor.forClass(MovimentoEstoqueMessageDTO.class);
        verify(fila, times(quantas)).enviarMovimentoEstoque(mensagens.capture());
        return mensagens.getAllValues();
    }

    /** Na transação que o {@code @Transactional} do consumidor abre: criado à mão, ele não passa pelo proxy do Spring. */
    private void entregar(MovimentoEstoqueMessageDTO mensagem) {
        SqsConsumerService consumidor =
                new SqsConsumerService(movimentoEstoqueRepository, produtoRepository, fila, movimentoEstoqueService);
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> consumidor.processarMovimentoEstoque(mensagem));
    }

    private MovimentoEstoqueDTO dto(int quantidade) {
        return dto(produtoId, ENTRADA, quantidade);
    }

    private static MovimentoEstoqueDTO dto(Long produto, TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueDTO movimento = new MovimentoEstoqueDTO();
        movimento.setProdutoId(produto);
        movimento.setTipoMovimentacao(tipo);
        movimento.setQuantidadeMovimentada(quantidade);
        return movimento;
    }

    private static void assertConflito(Resposta resposta, String mensagem) {
        assertThat(resposta.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resposta.corpo()).containsEntry("errorCode", "IDEMPOTENCY_KEY_CONFLICT").containsEntry("message", mensagem);
    }

    private void assertPublicacoes(int vezes, String usuario) {
        verify(messageBrokerService, times(vezes)).publicarMovimentoEstoque(any(), any(), any(), eq(usuario));
    }

    private List<MovimentoEstoque> movimentos(Long produto) {
        return movimentoEstoqueRepository.findByProdutoId(produto);
    }

    private int saldo(Long produto) {
        return produtoRepository.findById(produto).orElseThrow().getQuantidadeEmEstoque();
    }

    private Long novoProduto() {
        Produto produto = new Produto();
        produto.setDescricao(marca);
        produto.setValorFornecedor(BigDecimal.TEN);
        produto.setQuantidadeEmEstoque(SALDO_INICIAL);
        produto.setTipoProduto(tipoProdutoRepository.findById(1L).orElseThrow());
        return produtoRepository.save(produto).getId();
    }

    private static Map<String, Object> pedido(Long produto, TipoMovimentacao tipo, int quantidade) {
        return Map.of("tipoMovimentacao", tipo, "quantidadeMovimentada", quantidade, "produtoId", produto);
    }

    private Resposta postar(String usuario, String chaveOuNada, Long produto, TipoMovimentacao tipo, int quantidade) {
        EntityExchangeResult<Map<String, Object>> resposta = client.post().uri("/api/movimentos")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    headers.setBearerAuth(usuario);
                    if (chaveOuNada != null) {
                        headers.set("Idempotency-Key", chaveOuNada);
                    }
                })
                .body(pedido(produto, tipo, quantidade)).exchange().returnResult(JSON_OBJECT);
        return new Resposta(HttpStatus.valueOf(resposta.getStatus().value()), resposta.getResponseBody());
    }

    /** PUT ou DELETE num movimento, da Alice. */
    private Object enviar(HttpMethod metodo, Object movimentoId, Map<String, Object> corpo) {
        RestTestClient.RequestBodySpec pedido = client.method(metodo).uri("/api/movimentos/{id}", movimentoId)
                .headers(headers -> headers.setBearerAuth(ALICE));
        if (corpo != null) {
            pedido.contentType(MediaType.APPLICATION_JSON).body(corpo);
        }
        return pedido.exchange().returnResult(String.class).getStatus();
    }

    /** O que uma repetição tem de devolver igual: o status e o corpo, com o id e a data do movimento. */
    private record Resposta(HttpStatus status, Map<String, Object> corpo) {

        private Object id() {
            return corpo.get("id");
        }
    }
}
