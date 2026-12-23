package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueMessageDTO;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static br.com.vortex.application.service.ReposicaoCenarios.emParalelo;
import static br.com.vortex.application.service.ReposicaoCenarios.vezes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * O SQS entrega pelo menos uma vez: a mesma mensagem pode chegar de novo, até ao mesmo tempo. Quem barra a repetição é a
 * chave primária, então os cenários rodam no H2 e no PostgreSQL: um banco não prova o outro.
 */
abstract class MovimentoRepetidoCenarios {

    private static final int SALDO_INICIAL = 100;

    @Autowired
    private MovimentoEstoqueService movimentoEstoqueService;
    @Autowired
    private MovimentoEstoqueRepository movimentoEstoqueRepository;
    @Autowired
    private ProdutoRepository produtoRepository;
    @Autowired
    private TipoProdutoRepository tipoProdutoRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    /** Sem uso aqui: é o mesmo mock do {@link ReposicaoCenarios}, para os dois dividirem o contexto do Spring. */
    @MockitoBean
    private MessageBrokerService broker;

    private final SqsProducerService avisos = mock(SqsProducerService.class);
    private Long produtoId;

    @BeforeEach
    void produtoNovo() {
        Produto produto = new Produto();
        produto.setDescricao("Produto da fila");
        produto.setValorFornecedor(BigDecimal.TEN);
        produto.setQuantidadeEmEstoque(SALDO_INICIAL);
        produto.setTipoProduto(tipoProdutoRepository.findById(1L).orElseThrow());
        produtoId = produtoRepository.save(produto).getId();
    }

    @Test
    void aMensagemRepetidaNaoMudaNada() {
        MovimentoEstoqueMessageDTO entrada = mensagem(TipoMovimentacao.ENTRADA, 7);

        entregar(entrada);
        entregar(entrada);

        assertThat(movimentos()).hasSize(1);
        assertThat(saldo()).isEqualTo(SALDO_INICIAL + 7);
        verify(avisos).enviarAuditoria(eq("MOVIMENTO_PROCESSADO"), any(), any(), any(), any());
    }

    @RepeatedTest(5)
    void aMesmaMensagemEmParaleloGravaUmMovimentoSo() throws Exception {
        MovimentoEstoqueMessageDTO saida = mensagem(TipoMovimentacao.SAIDA, 7);

        List<Object> resultados = emParalelo(vezes(6, () -> {
            entregar(saida);
            return "sem erro";
        }));

        assertThat(resultados).containsOnly("sem erro");
        assertThat(movimentos()).hasSize(1);
        assertThat(saldo()).isEqualTo(SALDO_INICIAL - 7);
    }

    /** Duas iguais de propósito são duas operações: quem as distingue é o id, não o conteúdo. */
    @Test
    void duasOperacoesIguaisSaoDoisMovimentos() {
        entregar(mensagem(TipoMovimentacao.ENTRADA, 7));
        entregar(mensagem(TipoMovimentacao.ENTRADA, 7));

        assertThat(movimentos()).hasSize(2);
        assertThat(saldo()).isEqualTo(SALDO_INICIAL + 14);
    }

    @Test
    void aRepetidaNaoRecriaOMovimentoQueUmaPessoaExcluiu() {
        MovimentoEstoqueMessageDTO entrada = mensagem(TipoMovimentacao.ENTRADA, 7);
        entregar(entrada);
        movimentoEstoqueService.excluir(movimentos().getFirst().getId());

        entregar(entrada);

        assertThat(movimentos()).isEmpty();
        assertThat(saldo()).isEqualTo(SALDO_INICIAL);
    }

    /** Sem a marca ela iria para a DLQ, como se um movimento tivesse se perdido. */
    @Test
    void aRepetidaTerminaSemErroMesmoQueOProdutoNaoExistaMais() {
        MovimentoEstoqueMessageDTO entrada = mensagem(TipoMovimentacao.ENTRADA, 7);
        entregar(entrada);
        movimentoEstoqueService.excluir(movimentos().getFirst().getId());
        produtoRepository.deleteById(produtoId);

        entregar(entrada);

        assertThat(movimentos()).isEmpty();
    }

    /** A marca sai com a transação desfeita, ou a tentativa seguinte acharia que o movimento já foi gravado. */
    @Test
    void aQueFalhouNaoFicaMarcadaEGravaNaTentativaSeguinte() {
        MovimentoEstoqueMessageDTO saida = mensagem(TipoMovimentacao.SAIDA, SALDO_INICIAL + 5);
        assertThatThrownBy(() -> entregar(saida)).hasCauseInstanceOf(EstoqueInsuficienteException.class);

        entregar(mensagem(TipoMovimentacao.ENTRADA, 10));
        entregar(saida);

        assertThat(movimentos()).hasSize(2);
        assertThat(saldo()).isEqualTo(5);
    }

    /** A primeira desfaz a marca com as outras esperando: nenhuma pode sair da fila como se o movimento existisse. */
    @RepeatedTest(5)
    void asCopiasSimultaneasDeUmaQueFalhaFalhamTodas() throws Exception {
        MovimentoEstoqueMessageDTO saida = mensagem(TipoMovimentacao.SAIDA, SALDO_INICIAL + 5);

        List<Object> resultados = emParalelo(vezes(6, () -> {
            entregar(saida);
            return "sem erro";
        }));

        assertThat(resultados).hasSize(6).allSatisfy(r -> assertThat(r).isInstanceOf(IllegalStateException.class));
        entregar(mensagem(TipoMovimentacao.ENTRADA, 10));
        entregar(saida);
        assertThat(saldo()).isEqualTo(5);
    }

    /** Sem o id não há como reconhecer a repetição. O vazio valeria como id: a segunda mensagem assim se perderia. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void aMensagemSemIdVoltaParaAFila(String vazio) {
        MovimentoEstoqueMessageDTO semId = mensagem(TipoMovimentacao.ENTRADA, 7);
        semId.setOperationId(vazio);

        assertThatThrownBy(() -> entregar(semId)).isInstanceOf(IllegalStateException.class);

        assertThat(movimentos()).isEmpty();
        assertThat(saldo()).isEqualTo(SALDO_INICIAL);
    }

    /** Na transação que o {@code @Transactional} do consumidor abre: criado à mão, ele não passa pelo proxy do Spring. */
    private void entregar(MovimentoEstoqueMessageDTO mensagem) {
        SqsConsumerService consumidor = new SqsConsumerService(movimentoEstoqueRepository, produtoRepository, avisos);
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> consumidor.processarMovimentoEstoque(mensagem));
    }

    private List<MovimentoEstoque> movimentos() {
        return movimentoEstoqueRepository.findByProdutoId(produtoId);
    }

    private int saldo() {
        return produtoRepository.findById(produtoId).orElseThrow().getQuantidadeEmEstoque();
    }

    private MovimentoEstoqueMessageDTO mensagem(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueMessageDTO mensagem = new MovimentoEstoqueMessageDTO();
        mensagem.setOperationId(UUID.randomUUID().toString());
        mensagem.setProdutoId(produtoId);
        mensagem.setTipoMovimentacao(tipo);
        mensagem.setQuantidadeMovimentada(quantidade);
        return mensagem;
    }
}
