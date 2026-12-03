package br.com.vortex.application.service;

import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Um tipo de produto que ainda tem produtos não se exclui.
 */
class TipoProdutoServiceCoverageTest {

    private final TipoProdutoRepository tipoProdutoRepository = mock(TipoProdutoRepository.class);
    private final ProdutoRepository produtoRepository = mock(ProdutoRepository.class);
    private final TipoProdutoService service = new TipoProdutoService(tipoProdutoRepository, produtoRepository);

    @Test
    void excluirTipoComProdutosEhRecusado() {
        TipoProduto tipo = new TipoProduto();
        tipo.setId(1L);
        tipo.setNome("Papelaria");
        when(tipoProdutoRepository.findById(1L)).thenReturn(Optional.of(tipo));
        when(produtoRepository.existsByTipoProduto(tipo)).thenReturn(true);

        DataIntegrityViolationException erro = assertThrows(DataIntegrityViolationException.class,
                () -> service.excluir(1L));

        assertEquals("Não é possível excluir um tipo de produto que possui produtos associados", erro.getMessage());
        verify(tipoProdutoRepository, never()).delete(any());
    }
}
