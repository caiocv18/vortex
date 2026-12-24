package br.com.vortex.application.config;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.ProdutoService;
import br.com.vortex.application.service.TipoProdutoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Com o cache ligado e o Redis fora do ar, a operação segue pelo banco. Antes, a falha do Redis subia: as leituras
 * respondiam 500, e a gravação de produto também, com a mudança já salva.
 */
@SpringBootTest(properties = {"spring.cache.type=redis", "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=1"})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class RedisDownIntegrationTest {

    @Autowired
    private TipoProdutoService tipoProdutoService;
    @Autowired
    private ProdutoService produtoService;
    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;

    @Test
    void leEGravaPeloBanco(CapturedOutput log) {
        TipoProdutoDTO tipo = tipoProdutoService.criar(new TipoProdutoDTO(null, "Sem Redis"));
        assertThat(tipoProdutoService.buscarTodos()).contains(tipo);
        assertThat(tipoProdutoService.buscarPorId(tipo.getId())).isEqualTo(tipo);
        ProdutoDTO produto = produtoService.criar(new ProdutoDTO(null, "Sem Redis", BigDecimal.TEN, 5, tipo.getId()));

        MovimentoEstoqueDTO entrada = new MovimentoEstoqueDTO();
        entrada.setProdutoId(produto.getId());
        entrada.setTipoMovimentacao(TipoMovimentacao.ENTRADA);
        entrada.setQuantidadeMovimentada(3);
        Long movimentoId = movimentoEstoqueService.criar(entrada, "teste").getId();
        assertThat(produtoService.buscarPorId(produto.getId()).getQuantidadeEmEstoque()).isEqualTo(8);

        movimentoEstoqueService.excluir(movimentoId);
        produtoService.excluir(produto.getId());
        tipoProdutoService.excluir(tipo.getId());
        assertThat(tipoProdutoService.buscarTodos()).doesNotContain(tipo);

        // Prova que o cache estava ligado, e que ler, guardar, tirar um e limpar todos passaram pelo mesmo tratador
        assertThat(log).contains("failed to get entry", "failed to put entry", "failed to evict entry", "failed to clear entries",
                "Failed to connect to 127.0.0.1:1");
    }

    /** Na ordem contrária a limpeza viria antes do commit, e uma leitura simultânea guardaria de novo o valor velho. */
    @Test
    void oCacheFicaPorForaDaTransacao() {
        assertThat(Arrays.stream(((Advised) tipoProdutoService).getAdvisors())
                .map(advisor -> advisor.getAdvice().getClass().getSimpleName()))
                .containsSubsequence("CacheInterceptor", "TransactionInterceptor");
    }
}
