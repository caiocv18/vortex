package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.ReposicaoDTO;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.exception.ReposicaoRecusadaException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.exception.SaldoAcimaDoMaximoException;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.ReposicaoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Os cenários da reposição, os mesmos no H2 e no PostgreSQL: a trava de linha e o UNIQUE são do banco, então um não
 * prova o outro. O broker é simulado e disponível, para contar o que foi publicado.
 */
abstract class ReposicaoCenarios {

    private static final String USUARIO = "reposicao-test";
    private static final int SALDO_INICIAL = 100;

    @Autowired
    private ReposicaoService reposicaoService;
    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;
    @Autowired
    private ProdutoRepository produtoRepository;
    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;
    @Autowired
    private ReposicaoRepository reposicaoRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @MockitoBean
    private MessageBrokerService broker;

    private Long produtoId;
    private Long outroProdutoId;
    private String chave;

    @BeforeEach
    void doisProdutosNovos() {
        when(broker.isAvailable()).thenReturn(true);
        produtoId = novoProduto();
        outroProdutoId = novoProduto();
        chave = UUID.randomUUID().toString();
    }

    @Test
    void repetirAChaveDevolveOMesmoMovimentoSemSomarNemPublicarDeNovo() {
        ReposicaoDTO primeira = repor(produtoId, 7);
        ReposicaoDTO segunda = reposicaoService.repor(produtoId, 7, "outro motivo", " " + chave + " ", USUARIO);

        assertThat(primeira.repetida()).isFalse();
        assertThat(primeira.saldoAtual()).isEqualTo(SALDO_INICIAL + 7);
        assertThat(segunda.repetida()).isTrue();
        assertThat(segunda.movimentoId()).isEqualTo(primeira.movimentoId());
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 7);
        assertPublicacoes(1);
    }

    @RepeatedTest(5)
    void aMesmaChaveEmParaleloSomaUmaVez() throws Exception {
        List<Object> resultados = emParalelo(vezes(6, () -> repor(produtoId, 7)));

        assertThat(resultados).allSatisfy(r -> assertThat(r).isInstanceOf(ReposicaoDTO.class));
        assertThat(resultados).extracting(r -> ((ReposicaoDTO) r).movimentoId()).containsOnly(
                ((ReposicaoDTO) resultados.getFirst()).movimentoId());
        assertThat(resultados).filteredOn(r -> !((ReposicaoDTO) r).repetida()).hasSize(1);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 7);
        assertPublicacoes(1);
    }

    /** Cada produto tem a sua trava de linha, então aqui só o UNIQUE segura. */
    @RepeatedTest(10)
    void aMesmaChaveEmProdutosDiferentesEmParaleloGravaUmSo() throws Exception {
        List<Object> resultados = emParalelo(List.of(() -> repor(produtoId, 7), () -> repor(outroProdutoId, 7)));

        assertThat(resultados).filteredOn(ReposicaoDTO.class::isInstance).hasSize(1);
        assertThat(resultados).filteredOn(ReposicaoRecusadaException.class::isInstance).hasSize(1);
        assertThat(saldo(produtoId) + saldo(outroProdutoId)).isEqualTo(2 * SALDO_INICIAL + 7);
        assertPublicacoes(1);
    }

    /** Criar, alterar e excluir movimentos ao mesmo tempo que o agente repõe: cada efeito conta uma vez. */
    @RepeatedTest(5)
    void nenhumMovimentoSimultaneoPerdeSaldo() throws Exception {
        Long aAlterar = movimentoEstoqueService.criar(movimento(TipoMovimentacao.ENTRADA, 10), USUARIO).getId();
        Long aExcluir = movimentoEstoqueService.criar(movimento(TipoMovimentacao.ENTRADA, 20), USUARIO).getId();
        List<Callable<Object>> acoes = new ArrayList<>();
        acoes.addAll(vezes(3, () -> reposicaoService.repor(produtoId, 5, "motivo", UUID.randomUUID().toString(), USUARIO)));
        acoes.addAll(vezes(3, () -> movimentoEstoqueService.criar(movimento(TipoMovimentacao.SAIDA, 2), USUARIO)));
        acoes.add(() -> movimentoEstoqueService.atualizar(aAlterar, movimento(TipoMovimentacao.ENTRADA, 13)));
        acoes.add(() -> {
            movimentoEstoqueService.excluir(aExcluir);
            return "excluído";
        });

        List<Object> resultados = emParalelo(acoes);

        assertThat(resultados).noneMatch(Throwable.class::isInstance);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 3 * 5 - 3 * 2 + 13);
    }

    /** O efeito antigo sai do produto antigo, e o novo entra no novo. */
    @Test
    void trocarOProdutoDoMovimentoAcertaOsDoisSaldos() {
        MovimentoEstoqueDTO entrada = movimento(TipoMovimentacao.ENTRADA, 10);
        Long movimentoId = movimentoEstoqueService.criar(entrada, USUARIO).getId();
        entrada.setProdutoId(outroProdutoId);
        entrada.setQuantidadeMovimentada(4);

        movimentoEstoqueService.atualizar(movimentoId, entrada);

        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL);
        assertThat(saldo(outroProdutoId)).isEqualTo(SALDO_INICIAL + 4);
    }

    /**
     * O DELETE espera uma troca de produto do mesmo movimento. Quando ela termina, uma venda já está na fila do produto
     * novo: o DELETE tem de entrar atrás dela, e não mexer no saldo de um produto que não travou.
     */
    @Test
    void excluirDepoisDeUmaTrocaDeProdutoNaoApagaAVendaDoProdutoNovo() throws Exception {
        MovimentoEstoqueDTO entrada = movimento(TipoMovimentacao.ENTRADA, 10);
        Long movimentoId = movimentoEstoqueService.criar(entrada, USUARIO).getId();
        entrada.setProdutoId(outroProdutoId);
        MovimentoEstoqueDTO venda = movimento(TipoMovimentacao.SAIDA, 5);
        venda.setProdutoId(outroProdutoId);
        TransactionTemplate transacao = new TransactionTemplate(transactionManager);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            List<Future<?>> naFila = new ArrayList<>();
            transacao.executeWithoutResult(status -> {
                movimentoEstoqueService.atualizar(movimentoId, entrada);
                naFila.add(executor.submit(() -> transacao.executeWithoutResult(s -> {
                    movimentoEstoqueService.criar(venda, USUARIO);
                    esperar();
                })));
                naFila.add(executor.submit(() -> movimentoEstoqueService.excluir(movimentoId)));
                esperar();
                assertThat(naFila).noneMatch(Future::isDone);
            });
            for (Future<?> futuro : naFila) {
                futuro.get();
            }
        }

        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL);
        assertThat(saldo(outroProdutoId)).isEqualTo(SALDO_INICIAL - 5);
    }

    /** Desfazer uma entrada já vendida deixaria o saldo negativo: é recusa de negócio, não erro interno. */
    @Test
    void desfazerUmaEntradaJaVendidaEhRecusado() {
        MovimentoEstoqueDTO entrada = movimento(TipoMovimentacao.ENTRADA, 10);
        Long movimentoId = movimentoEstoqueService.criar(entrada, USUARIO).getId();
        movimentoEstoqueService.criar(movimento(TipoMovimentacao.SAIDA, SALDO_INICIAL + 8), USUARIO);
        entrada.setProdutoId(outroProdutoId);
        // A tela mostra este texto: ele fala da entrada, e não do que a edição pediu nem do saldo negativo do meio da conta
        String recusa = "Esta entrada já foi usada. Quantidade da entrada: 10, em estoque: 2";

        for (MovimentoEstoqueDTO edicao : List.of(
                entrada, movimento(TipoMovimentacao.ENTRADA, 7), movimento(TipoMovimentacao.SAIDA, 1))) {
            assertThatThrownBy(() -> movimentoEstoqueService.atualizar(movimentoId, edicao))
                    .isInstanceOf(EstoqueInsuficienteException.class).hasMessage(recusa);
        }
        assertThatThrownBy(() -> movimentoEstoqueService.excluir(movimentoId))
                .isInstanceOf(EstoqueInsuficienteException.class).hasMessage(recusa);

        assertThat(saldo(produtoId)).isEqualTo(2);
        assertThat(saldo(outroProdutoId)).isEqualTo(SALDO_INICIAL);

        // As 8 unidades usadas são o menor valor que a entrada pode ter
        movimentoEstoqueService.atualizar(movimentoId, movimento(TipoMovimentacao.ENTRADA, 8));
        assertThat(saldo(produtoId)).isZero();
    }

    @ParameterizedTest(name = "outro produto: {0}, quantidade {1}")
    @CsvSource({"true, 7", "false, 8"})
    void aMesmaChaveComOutrosDadosEhConflito(boolean outroProduto, int quantidade) {
        repor(produtoId, 7);

        assertThatThrownBy(() -> repor(outroProduto ? outroProdutoId : produtoId, quantidade))
                .isInstanceOf(ReposicaoRecusadaException.class)
                .hasMessageContaining("já foi usada para repor 7 unidades do produto " + produtoId);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL + 7);
        assertThat(saldo(outroProdutoId)).isEqualTo(SALDO_INICIAL);
    }

    @Test
    void aReposicaoQueUmaPessoaDesfezNaoVolta() {
        Long movimentoId = repor(produtoId, 7).movimentoId();
        movimentoEstoqueService.excluir(movimentoId);

        assertThatThrownBy(() -> repor(produtoId, 7))
                .isInstanceOf(ReposicaoRecusadaException.class)
                .hasMessageContaining("Reposição desfeita: o movimento " + movimentoId);
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL);
    }

    /** O PostgreSQL recusaria o texto, e o agente receberia um erro interno sem saber o que corrigir. */
    @Test
    void oTextoComCaractereNuloEhRecusado() {
        assertTextoRecusado("estoque\0baixo", chave, "O campo justificativa não pode ter o caractere nulo.");
        assertTextoRecusado("estoque baixo", "chave\0nula", "O campo chaveIdempotencia não pode ter o caractere nulo.");

        assertNadaGravado();
    }

    @Test
    void aReposicaoQuePassariaDoMaximoNaoGastaAChave() {
        saldoDoProduto(Integer.MAX_VALUE - 6);

        assertThatThrownBy(() -> repor(produtoId, 7)).isInstanceOf(SaldoAcimaDoMaximoException.class);

        saldoDoProduto(SALDO_INICIAL);
        assertThat(repor(produtoId, 7).repetida()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 1001})
    void aQuantidadeForaDaFaixaEhRecusada(int quantidade) {
        assertThatThrownBy(() -> repor(produtoId, quantidade))
                .isInstanceOf(ReposicaoRecusadaException.class)
                .hasMessage("A quantidade deve ficar entre 1 e 1000 unidades por chamada; veio " + quantidade + ".");
        assertNadaGravado();
    }

    @Test
    void oTetoExatoPassa() {
        assertThat(repor(produtoId, 1000).saldoAtual()).isEqualTo(SALDO_INICIAL + 1000);
    }

    @Test
    void oTextoVazioOuLongoDemaisEhRecusado() {
        assertTextoRecusado("motivo", "  ", "chaveIdempotencia deve ter de 1 a 100 caracteres; veio com 0.");
        assertTextoRecusado("motivo", "c".repeat(101), "chaveIdempotencia deve ter de 1 a 100 caracteres; veio com 101.");
        assertTextoRecusado("", chave, "justificativa deve ter de 1 a 500 caracteres; veio com 0.");
        assertTextoRecusado("j".repeat(501), chave, "justificativa deve ter de 1 a 500 caracteres; veio com 501.");
        assertNadaGravado();
    }

    @Test
    void oProdutoInexistenteNaoGastaAChave() {
        assertThatThrownBy(() -> repor(999_999L, 7)).isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Produto não encontrado com id: '999999'");

        assertThat(repor(produtoId, 7).repetida()).isFalse();
    }

    private void saldoDoProduto(int saldo) {
        Produto produto = produtoRepository.findById(produtoId).orElseThrow();
        produto.setQuantidadeEmEstoque(saldo);
        produtoRepository.save(produto);
    }

    private ReposicaoDTO repor(Long produto, int quantidade) {
        return reposicaoService.repor(produto, quantidade, "motivo", chave, USUARIO);
    }

    private void assertTextoRecusado(String justificativa, String chaveInvalida, String mensagem) {
        assertThatThrownBy(() -> reposicaoService.repor(produtoId, 7, justificativa, chaveInvalida, USUARIO))
                .isInstanceOf(ReposicaoRecusadaException.class).hasMessageEndingWith(mensagem);
    }

    private void assertNadaGravado() {
        assertThat(saldo(produtoId)).isEqualTo(SALDO_INICIAL);
        assertThat(reposicaoRepository.findByChaveIdempotencia(chave)).isEmpty();
        assertPublicacoes(0);
    }

    private void assertPublicacoes(int vezes) {
        verify(broker, times(vezes)).publicarMovimentoEstoque(any(), any(), any(), eq(USUARIO));
    }

    private int saldo(Long id) {
        return produtoRepository.findById(id).orElseThrow().getQuantidadeEmEstoque();
    }

    private Long novoProduto() {
        Produto produto = new Produto();
        produto.setDescricao("Produto da reposição");
        produto.setValorFornecedor(BigDecimal.TEN);
        produto.setQuantidadeEmEstoque(SALDO_INICIAL);
        produto.setTipoProduto(tipoProdutoRepository.findById(1L).orElseThrow());
        return produtoRepository.save(produto).getId();
    }

    private MovimentoEstoqueDTO movimento(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueDTO movimento = new MovimentoEstoqueDTO();
        movimento.setProdutoId(produtoId);
        movimento.setTipoMovimentacao(tipo);
        movimento.setQuantidadeMovimentada(quantidade);
        return movimento;
    }

    private static List<Callable<Object>> vezes(int n, Callable<Object> acao) {
        return Collections.nCopies(n, acao);
    }

    /** Tempo para as outras transações chegarem à trava; bem abaixo do limite de espera do H2. */
    private static void esperar() {
        LockSupport.parkNanos(Duration.ofMillis(300).toNanos());
    }

    /** Larga todas juntas e devolve, na ordem, o resultado ou a exceção de cada uma. */
    private static List<Object> emParalelo(List<Callable<Object>> acoes) throws InterruptedException {
        CyclicBarrier largada = new CyclicBarrier(acoes.size());
        try (ExecutorService executor = Executors.newFixedThreadPool(acoes.size())) {
            List<Future<Object>> futuros = executor.invokeAll(acoes.stream().<Callable<Object>>map(acao -> () -> {
                largada.await();
                return acao.call();
            }).toList());
            List<Object> resultados = new ArrayList<>();
            for (Future<Object> futuro : futuros) {
                try {
                    resultados.add(futuro.get());
                } catch (ExecutionException e) {
                    resultados.add(e.getCause());
                }
            }
            return resultados;
        }
    }
}
