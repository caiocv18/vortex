package br.com.vortex.application.service;

import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.exception.ResourceInUseException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Criar e atualizar produto exigem um tipo existente; sem quantidade, o produto nasce com estoque zero; e um produto
 * com movimentos não se exclui.
 */
class ProdutoServiceCoverageTest {

    private static final long TIPO_ID = 1L;
    private static final long PRODUTO_ID = 7L;

    private ProdutoRepository produtoRepository;
    private TipoProdutoRepository tipoProdutoRepository;
    private MovimentoEstoqueRepository movimentoRepository;
    private ProdutoService service;

    @BeforeEach
    void setUp() {
        produtoRepository = mock(ProdutoRepository.class);
        tipoProdutoRepository = mock(TipoProdutoRepository.class);
        movimentoRepository = mock(MovimentoEstoqueRepository.class);
        service = new ProdutoService(produtoRepository, tipoProdutoRepository, movimentoRepository);
        when(produtoRepository.saveAndFlush(any(Produto.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void criarSemQuantidadeComecaComEstoqueZero() {
        when(tipoProdutoRepository.findById(TIPO_ID)).thenReturn(Optional.of(tipo()));

        ProdutoDTO criado = service.criar(dto(null));

        assertEquals(0, criado.getQuantidadeEmEstoque());
        assertEquals(TIPO_ID, criado.getTipoProdutoId());
    }

    @Test
    void criarComQuantidadeGuardaAQuantidadeInformada() {
        when(tipoProdutoRepository.findById(TIPO_ID)).thenReturn(Optional.of(tipo()));

        ProdutoDTO criado = service.criar(dto(12));

        assertEquals(12, criado.getQuantidadeEmEstoque());
    }

    @Test
    void criarComTipoInexistenteFalhaSemGravar() {
        when(tipoProdutoRepository.findById(TIPO_ID)).thenReturn(Optional.empty());

        ResourceNotFoundException erro = assertThrows(ResourceNotFoundException.class, () -> service.criar(dto(3)));

        assertEquals("TipoProduto não encontrado com id: '1'", erro.getMessage());
        verify(produtoRepository, never()).saveAndFlush(any());
    }

    @Test
    void atualizarComTipoInexistenteFalhaSemGravar() {
        when(produtoRepository.buscarParaAtualizar(PRODUTO_ID)).thenReturn(Optional.of(produto()));
        when(tipoProdutoRepository.findById(TIPO_ID)).thenReturn(Optional.empty());

        ResourceNotFoundException erro = assertThrows(ResourceNotFoundException.class,
                () -> service.atualizar(PRODUTO_ID, dto(3)));

        assertEquals("TipoProduto não encontrado com id: '1'", erro.getMessage());
        verify(produtoRepository, never()).saveAndFlush(any());
    }

    @Test
    void excluirProdutoComMovimentosEhRecusado() {
        Produto produto = produto();
        when(produtoRepository.findById(PRODUTO_ID)).thenReturn(Optional.of(produto));
        when(movimentoRepository.existsByProduto(produto)).thenReturn(true);

        ResourceInUseException erro = assertThrows(ResourceInUseException.class,
                () -> service.excluir(PRODUTO_ID));

        assertEquals("Não é possível excluir um produto que possui movimentos de estoque associados",
                erro.getMessage());
        verify(produtoRepository, never()).delete(any());
    }

    /** Só a chave estrangeira quer dizer "em uso": outra falha do banco sobe como veio e vira o 500 com ID de erro. */
    @Test
    void outraFalhaDoBancoNaExclusaoNaoViraEmUso() {
        when(produtoRepository.findById(PRODUTO_ID)).thenReturn(Optional.of(produto()));
        doThrow(new CannotAcquireLockException("linha travada")).when(produtoRepository).flush();

        assertThrows(CannotAcquireLockException.class, () -> service.excluir(PRODUTO_ID));
    }

    private static ProdutoDTO dto(Integer quantidade) {
        ProdutoDTO dto = new ProdutoDTO();
        dto.setDescricao("Caneta azul");
        dto.setValorFornecedor(new BigDecimal("1.20"));
        dto.setQuantidadeEmEstoque(quantidade);
        dto.setTipoProdutoId(TIPO_ID);
        return dto;
    }

    private static TipoProduto tipo() {
        TipoProduto tipo = new TipoProduto();
        tipo.setId(TIPO_ID);
        tipo.setNome("Papelaria");
        return tipo;
    }

    private static Produto produto() {
        Produto produto = new Produto();
        produto.setId(PRODUTO_ID);
        produto.setDescricao("Caneta preta");
        produto.setValorFornecedor(new BigDecimal("1.00"));
        produto.setQuantidadeEmEstoque(4);
        produto.setTipoProduto(tipo());
        return produto;
    }
}
