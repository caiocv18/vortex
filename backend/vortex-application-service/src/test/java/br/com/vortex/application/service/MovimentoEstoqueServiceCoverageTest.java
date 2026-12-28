package br.com.vortex.application.service;

import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.exception.EstoqueInsuficienteException;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Efeito de cada movimento no estoque: a saída sem estoque é recusada antes de gravar, o alerta segue o estoque que
 * sobrou, e a atualização desfaz o movimento antigo antes de aplicar o novo. Um movimento sem tipo não mexe no
 * estoque. O preço de uma venda já gravada não segue o custo do produto: só muda quando a edição faz outra venda.
 */
class MovimentoEstoqueServiceCoverageTest {

    private static final long PRODUTO_ID = 7L;
    private static final long OUTRO_PRODUTO_ID = 8L;
    private static final long MOVIMENTO_ID = 3L;

    private MovimentoEstoqueRepository movimentoRepository;
    private ProdutoRepository produtoRepository;
    private MessageBrokerService broker;
    private MovimentoEstoqueService service;
    private Produto produto;

    @BeforeEach
    void setUp() {
        movimentoRepository = mock(MovimentoEstoqueRepository.class);
        produtoRepository = mock(ProdutoRepository.class);
        broker = mock(MessageBrokerService.class);
        produto = produto(20);
        when(produtoRepository.findById(PRODUTO_ID)).thenReturn(Optional.of(produto));
        when(produtoRepository.buscarParaAtualizar(PRODUTO_ID)).thenReturn(Optional.of(produto));
        when(movimentoRepository.save(any(MovimentoEstoque.class))).thenAnswer(call -> call.getArgument(0));
        service = new MovimentoEstoqueService(movimentoRepository, produtoRepository,
                new StaticListableBeanFactory().getBeanProvider(SqsProducerService.class), broker, false);
    }

    @Test
    void saidaSemEstoqueEhRecusadaSemGravarNada() {
        EstoqueInsuficienteException erro = assertThrows(EstoqueInsuficienteException.class,
                () -> service.criar(dto(TipoMovimentacao.SAIDA, 21), "alice"));

        assertEquals("Estoque insuficiente para o produto ID 7. Disponível: 20, Solicitado: 21", erro.getMessage());
        assertEquals(20, produto.getQuantidadeEmEstoque());
        verify(produtoRepository, never()).save(any());
        verify(movimentoRepository, never()).save(any());
    }

    @Test
    void saidaQueEsgotaOEstoquePublicaOAlertaDeEsgotado() {
        when(broker.isAvailable()).thenReturn(true);

        MovimentoEstoqueDTO criado = service.criar(dto(TipoMovimentacao.SAIDA, 20), "alice");

        assertEquals(0, produto.getQuantidadeEmEstoque());
        assertEquals(new BigDecimal("13.50"), criado.getValorVenda());
        verify(broker).publicarAlertaEstoqueEsgotado(produto, "alice");
        verify(broker, never()).publicarAlertaEstoqueCritico(any(), anyInt(), anyString());
        verify(broker, never()).publicarAlertaEstoqueBaixo(any(), anyInt(), anyString());
    }

    @Test
    void saidaQueDeixaAteCincoPublicaOAlertaCritico() {
        when(broker.isAvailable()).thenReturn(true);

        service.criar(dto(TipoMovimentacao.SAIDA, 15), "alice");

        assertEquals(5, produto.getQuantidadeEmEstoque());
        verify(broker).publicarAlertaEstoqueCritico(produto, 5, "alice");
        verify(broker, never()).publicarAlertaEstoqueEsgotado(any(), anyString());
        verify(broker, never()).publicarAlertaEstoqueBaixo(any(), anyInt(), anyString());
    }

    @Test
    void movimentoSemTipoNaoMexeNoEstoque() {
        MovimentoEstoqueDTO criado = service.criar(dto(null, 4), "alice");

        assertEquals(20, produto.getQuantidadeEmEstoque());
        assertNull(criado.getValorVenda());
        verify(produtoRepository).save(produto);
    }

    @Test
    void atualizarDeSaidaParaSaidaDevolveAntesDeTirarDeNovo() {
        // estoque 20 depois de uma saída de 8: devolve 8 (28) e tira 25 (3)
        MovimentoEstoque movimento = movimento(TipoMovimentacao.SAIDA, 8);
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(movimento));

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, dto(TipoMovimentacao.SAIDA, 25));

        assertEquals(3, produto.getQuantidadeEmEstoque());
        assertEquals(new BigDecimal("13.50"), atualizado.getValorVenda());
        assertEquals(25, atualizado.getQuantidadeMovimentada());
        assertEquals(TipoMovimentacao.SAIDA, atualizado.getTipoMovimentacao());
    }

    @Test
    void editarSoAQuantidadeDaSaidaMantemOPrecoDaVenda() {
        MovimentoEstoque venda = venda("13.50");
        produto.setValorFornecedor(new BigDecimal("20.00"));

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, dto(TipoMovimentacao.SAIDA, 5));

        assertEquals(new BigDecimal("13.50"), atualizado.getValorVenda());
        assertEquals(new BigDecimal("13.50"), venda.getValorVenda());
        assertEquals(5, atualizado.getQuantidadeMovimentada());
    }

    @Test
    void trocarOProdutoDaSaidaUsaOCustoAtualDoProdutoNovo() {
        venda("13.50");
        Produto outro = produto(30);
        outro.setId(OUTRO_PRODUTO_ID);
        outro.setValorFornecedor(new BigDecimal("40.00"));
        when(produtoRepository.findById(OUTRO_PRODUTO_ID)).thenReturn(Optional.of(outro));
        MovimentoEstoqueDTO edicao = dto(TipoMovimentacao.SAIDA, 8);
        edicao.setProdutoId(OUTRO_PRODUTO_ID);

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, edicao);

        assertEquals(new BigDecimal("54.00"), atualizado.getValorVenda());
        assertEquals(OUTRO_PRODUTO_ID, atualizado.getProdutoId());
    }

    @Test
    void entradaQueViraSaidaUsaOCustoAtual() {
        MovimentoEstoque entrada = movimento(TipoMovimentacao.ENTRADA, 5);
        // A API grava entrada sem preço; um que esteja no banco não é de venda, e não pode virar o preço dela
        entrada.setValorVenda(new BigDecimal("9.99"));
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(entrada));
        produto.setValorFornecedor(new BigDecimal("20.00"));

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, dto(TipoMovimentacao.SAIDA, 5));

        assertEquals(new BigDecimal("27.00"), atualizado.getValorVenda());
    }

    @Test
    void saidaSemPrecoGravadoUsaOCustoAtual() {
        venda(null);
        produto.setValorFornecedor(new BigDecimal("20.00"));

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, dto(TipoMovimentacao.SAIDA, 8));

        assertEquals(new BigDecimal("27.00"), atualizado.getValorVenda());
    }

    @Test
    void atualizarParaSaidaMaiorQueOEstoqueEhRecusado() {
        MovimentoEstoque movimento = movimento(TipoMovimentacao.ENTRADA, 5);
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(movimento));

        EstoqueInsuficienteException erro = assertThrows(EstoqueInsuficienteException.class,
                () -> service.atualizar(MOVIMENTO_ID, dto(TipoMovimentacao.SAIDA, 16)));

        assertEquals("Estoque insuficiente para o produto ID 7. Disponível: 15, Solicitado: 16", erro.getMessage());
        verify(produtoRepository, never()).save(any());
        verify(movimentoRepository, never()).save(any());
    }

    @Test
    void atualizarMovimentoSemTipoParaSemTipoNaoMexeNoEstoque() {
        MovimentoEstoque movimento = movimento(null, 5);
        movimento.setValorVenda(new BigDecimal("9.99"));
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(movimento));

        MovimentoEstoqueDTO atualizado = service.atualizar(MOVIMENTO_ID, dto(null, 6));

        assertEquals(20, produto.getQuantidadeEmEstoque());
        assertEquals(new BigDecimal("9.99"), atualizado.getValorVenda());
        assertEquals(6, atualizado.getQuantidadeMovimentada());
    }

    @Test
    void excluirMovimentoSemTipoNaoMexeNoEstoque() {
        MovimentoEstoque movimento = movimento(null, 5);
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(movimento));

        service.excluir(MOVIMENTO_ID);

        assertEquals(20, produto.getQuantidadeEmEstoque());
        verify(produtoRepository).save(produto);
        verify(movimentoRepository).delete(movimento);
    }

    /** Uma saída de 8 já gravada, com o preço da época (nulo quando não foi gravado). */
    private MovimentoEstoque venda(String valorVenda) {
        MovimentoEstoque venda = movimento(TipoMovimentacao.SAIDA, 8);
        venda.setValorVenda(valorVenda == null ? null : new BigDecimal(valorVenda));
        when(movimentoRepository.findById(MOVIMENTO_ID)).thenReturn(Optional.of(venda));
        return venda;
    }

    private MovimentoEstoque movimento(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoque movimento = new MovimentoEstoque();
        movimento.setId(MOVIMENTO_ID);
        movimento.setTipoMovimentacao(tipo);
        movimento.setQuantidadeMovimentada(quantidade);
        movimento.setProduto(produto);
        return movimento;
    }

    private static MovimentoEstoqueDTO dto(TipoMovimentacao tipo, int quantidade) {
        MovimentoEstoqueDTO dto = new MovimentoEstoqueDTO();
        dto.setProdutoId(PRODUTO_ID);
        dto.setTipoMovimentacao(tipo);
        dto.setQuantidadeMovimentada(quantidade);
        return dto;
    }

    private static Produto produto(int estoque) {
        TipoProduto tipo = new TipoProduto();
        tipo.setId(1L);
        tipo.setNome("Papelaria");
        Produto produto = new Produto();
        produto.setId(PRODUTO_ID);
        produto.setDescricao("Caneta azul");
        produto.setValorFornecedor(new BigDecimal("10.00"));
        produto.setQuantidadeEmEstoque(estoque);
        produto.setTipoProduto(tipo);
        return produto;
    }
}
