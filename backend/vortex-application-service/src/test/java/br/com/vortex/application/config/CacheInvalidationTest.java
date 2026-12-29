package br.com.vortex.application.config;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.MovimentoIdempotenteRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.ReposicaoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import br.com.vortex.application.service.MessageBrokerService;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.MovimentoIdempotenteService;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.ReposicaoService;
import br.com.vortex.application.service.SqsConsumerService;
import br.com.vortex.application.service.SqsProducerService;
import br.com.vortex.application.service.TipoProdutoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.interceptor.SimpleKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * O que cada gravação tira do cache, com o cache na memória no lugar do Redis. Os produtos 1 e 2 e os tipos 1 e 2 estão
 * guardados antes de cada caso, e a lista de tipos também. Limpar com a transação aberta reprova qualquer um deles.
 */
@SpringJUnitConfig
@TestPropertySource(properties = "vortex.mcp.reposicao.max-quantidade=1000")
class CacheInvalidationTest {

    @Configuration
    @EnableCaching(order = 0)
    @EnableTransactionManagement
    @Import({TipoProdutoService.class, ProdutoService.class, MovimentoEstoqueService.class, SqsConsumerService.class,
            ReposicaoService.class, MovimentoIdempotenteService.class})
    static class Config {

        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager() {
                @Override
                protected Cache createConcurrentMapCache(String name) {
                    return new CacheLimpoSoDepoisDoCommit(name);
                }
            };
        }

        /** Sem banco: basta a transação existir, para se saber se a limpeza veio dentro dela. */
        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                private final ThreadLocal<Object> aberta = new ThreadLocal<>();

                @Override
                protected Object doGetTransaction() {
                    return aberta;
                }

                @Override
                protected boolean isExistingTransaction(Object transaction) {
                    return aberta.get() != null;
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                    aberta.set(definition);
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                    // Nada a gravar
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                    // Nada a desfazer
                }

                @Override
                protected void doCleanupAfterCompletion(Object transaction) {
                    aberta.remove();
                }
            };
        }
    }

    private static final class CacheLimpoSoDepoisDoCommit extends ConcurrentMapCache {

        private CacheLimpoSoDepoisDoCommit(String name) {
            super(name);
        }

        @Override
        public void evict(Object key) {
            exigirForaDaTransacao();
            super.evict(key);
        }

        @Override
        public void clear() {
            exigirForaDaTransacao();
            super.clear();
        }

        private void exigirForaDaTransacao() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .as("limpou o cache " + getName() + " antes do commit").isFalse();
        }
    }

    @Autowired
    private CacheManager cacheManager;
    @Autowired
    private TipoProdutoService tipoProdutoService;
    @Autowired
    private ProdutoService produtoService;
    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;
    @Autowired
    private SqsConsumerService sqsConsumerService;
    @Autowired
    private ReposicaoService reposicaoService;
    @Autowired
    private MovimentoIdempotenteService movimentoIdempotenteService;

    @MockitoBean
    private TipoProdutoRepository tipoProdutoRepository;
    @MockitoBean
    private ProdutoRepository produtoRepository;
    @MockitoBean
    private MovimentoEstoqueRepository movimentoEstoqueRepository;
    @MockitoBean
    private ReposicaoRepository reposicaoRepository;
    @MockitoBean
    private MovimentoIdempotenteRepository movimentoIdempotenteRepository;
    @MockitoBean
    private MessageBrokerService messageBrokerService;
    @MockitoBean
    private SqsProducerService sqsProducerService;

    @BeforeEach
    void tudoGuardado() {
        when(tipoProdutoRepository.findById(anyLong())).thenAnswer(i -> Optional.of(tipo(i.getArgument(0))));
        when(produtoRepository.findById(anyLong())).thenAnswer(i -> Optional.of(produto(i.getArgument(0))));
        when(produtoRepository.buscarParaAtualizar(anyLong())).thenAnswer(i -> Optional.of(produto(i.getArgument(0))));
        when(movimentoEstoqueRepository.findById(9L)).thenReturn(Optional.of(entradaDoProduto1()));
        when(movimentoEstoqueRepository.travarEBuscarProdutoId(9L)).thenReturn(Optional.of(1L));
        when(reposicaoRepository.findByChaveIdempotencia(any())).thenReturn(Optional.empty());
        when(movimentoIdempotenteRepository.findByUsuarioAndChaveIdempotencia(any(), any())).thenReturn(Optional.empty());
        aoGravar(tipoProdutoRepository, i -> i.getArgument(0));
        aoGravar(produtoRepository, i -> i.getArgument(0));
        aoGravar(movimentoEstoqueRepository, i -> i.getArgument(0));
        aoGravar(reposicaoRepository, i -> i.getArgument(0));
        aoGravar(movimentoIdempotenteRepository, i -> i.getArgument(0));

        for (long id = 1; id <= 2; id++) {
            produtos().put(id, "produto " + id);
            tipos().put(id, "tipo " + id);
        }
        tipos().put(SimpleKey.EMPTY, "lista de tipos");
    }

    @Test
    void criarUmTipoLimpaOsTipos() {
        tipoProdutoService.criar(new TipoProdutoDTO(null, "Livros"));

        assertOsTiposSairam();
    }

    @Test
    void alterarUmTipoLimpaOsTipos() {
        tipoProdutoService.atualizar(1L, new TipoProdutoDTO(1L, "Livros"));

        assertOsTiposSairam();
    }

    @Test
    void excluirUmTipoLimpaOsTipos() {
        tipoProdutoService.excluir(1L);

        assertOsTiposSairam();
    }

    @Test
    void alterarOuExcluirUmProdutoLimpaSoEle() {
        produtoService.atualizar(1L, new ProdutoDTO(1L, "Mouse", BigDecimal.TEN, 5, 1L));
        assertProdutosGuardados(false, true);

        produtoService.excluir(2L);
        assertProdutosGuardados(false, false);
        assertOsTiposFicaram();
    }

    /** No banco em memória o id do produto novo pode ser o de um que o Redis guardou antes de a aplicação reiniciar. */
    @Test
    void criarUmProdutoLimpaSoOIdQueEleRecebeu() {
        aoGravar(produtoRepository, i -> produto(2L));

        produtoService.criar(new ProdutoDTO(null, "Mouse", BigDecimal.TEN, 5, 1L));

        assertProdutosGuardados(true, false);
        assertOsTiposFicaram();
    }

    /** O produto guardado leva o saldo: sem isto, a tela mostraria o de antes do movimento por até 30 minutos. */
    @Test
    void criarUmMovimentoLimpaOProdutoDele() {
        movimentoEstoqueService.criar(entrada(1L), "teste");

        assertProdutosGuardados(false, true);
    }

    @Test
    void oMovimentoComChaveLimpaOProdutoDele() {
        movimentoIdempotenteService.criar(entrada(1L), "teste", UUID.randomUUID());

        assertProdutosGuardados(false, true);
    }

    @Test
    void aReposicaoLimpaOProdutoDela() {
        reposicaoService.repor(1L, 5, "estoque baixo", "chave-1", "teste");

        assertProdutosGuardados(false, true);
    }

    @Test
    void alterarUmMovimentoLimpaTodosOsProdutosPorqueElePodeMudarDeProduto() {
        movimentoEstoqueService.atualizar(9L, entrada(2L));

        assertProdutosGuardados(false, false);
    }

    @Test
    void excluirUmMovimentoLimpaTodosOsProdutos() {
        movimentoEstoqueService.excluir(9L);

        assertProdutosGuardados(false, false);
    }

    @Test
    void oMovimentoDaFilaLimpaOProdutoDele() {
        MovimentoEstoqueMessageDTO mensagem = new MovimentoEstoqueMessageDTO();
        mensagem.setOperationId("op-1");
        mensagem.setProdutoId(1L);
        mensagem.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        mensagem.setQuantidadeMovimentada(3);

        sqsConsumerService.processarMovimentoEstoque(mensagem);

        assertProdutosGuardados(false, true);
    }

    /** Para o cache tanto faz se o serviço grava com {@code save} ou com {@code saveAndFlush}. */
    private static <T> void aoGravar(JpaRepository<T, Long> repositorio, Answer<T> devolver) {
        when(repositorio.save(any())).thenAnswer(devolver);
        when(repositorio.saveAndFlush(any())).thenAnswer(devolver);
    }

    private Cache produtos() {
        return cacheManager.getCache("produtos");
    }

    private Cache tipos() {
        return cacheManager.getCache("produto-types");
    }

    private void assertProdutosGuardados(boolean primeiro, boolean segundo) {
        assertThat(produtos().get(1L) != null).as("produto 1 no cache").isEqualTo(primeiro);
        assertThat(produtos().get(2L) != null).as("produto 2 no cache").isEqualTo(segundo);
    }

    private void assertOsTiposSairam() {
        assertThat(tipos().get(SimpleKey.EMPTY)).isNull();
        assertThat(tipos().get(1L)).isNull();
        assertThat(tipos().get(2L)).isNull();
    }

    private void assertOsTiposFicaram() {
        assertThat(tipos().get(SimpleKey.EMPTY)).isNotNull();
        assertThat(tipos().get(1L)).isNotNull();
        assertThat(tipos().get(2L)).isNotNull();
    }

    private static TipoProduto tipo(Long id) {
        TipoProduto tipo = new TipoProduto();
        tipo.setId(id);
        tipo.setNome("Tipo " + id);
        return tipo;
    }

    private static Produto produto(Long id) {
        Produto produto = new Produto();
        produto.setId(id);
        produto.setDescricao("Produto " + id);
        produto.setValorFornecedor(BigDecimal.TEN);
        produto.setQuantidadeEmEstoque(50);
        produto.setTipoProduto(tipo(1L));
        return produto;
    }

    private static MovimentoEstoque entradaDoProduto1() {
        MovimentoEstoque movimento = new MovimentoEstoque();
        movimento.setId(9L);
        movimento.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        movimento.setQuantidadeMovimentada(5);
        movimento.setProduto(produto(1L));
        return movimento;
    }

    private static MovimentoEstoqueDTO entrada(Long produtoId) {
        MovimentoEstoqueDTO movimento = new MovimentoEstoqueDTO();
        movimento.setProdutoId(produtoId);
        movimento.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        movimento.setQuantidadeMovimentada(3);
        return movimento;
    }
}
