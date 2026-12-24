package br.com.vortex.application.service;

import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.exception.ResourceInUseException;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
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

        ResourceInUseException erro = assertThrows(ResourceInUseException.class,
                () -> service.excluir(1L));

        assertEquals("Não é possível excluir um tipo de produto que possui produtos associados", erro.getMessage());
        verify(tipoProdutoRepository, never()).delete(any());
    }

    /** Só a chave estrangeira quer dizer "em uso": outra falha do banco sobe como veio e vira o 500 com ID de erro. */
    @Test
    void outraFalhaDoBancoNaExclusaoNaoViraEmUso() {
        when(tipoProdutoRepository.findById(1L)).thenReturn(Optional.of(new TipoProduto()));
        doThrow(new CannotAcquireLockException("linha travada")).when(tipoProdutoRepository).flush();

        assertThrows(CannotAcquireLockException.class, () -> service.excluir(1L));
    }

    /** Só o UNIQUE quer dizer "nome repetido": outra recusa do banco sobe como veio. */
    @Test
    void outraViolacaoAoGravarNaoViraNomeRepetido() {
        DataIntegrityViolationException outra = new DataIntegrityViolationException("outra restrição");
        when(tipoProdutoRepository.saveAndFlush(any())).thenThrow(outra);
        TipoProdutoDTO tipo = new TipoProdutoDTO(null, "Papelaria");

        assertSame(outra, assertThrows(DataIntegrityViolationException.class, () -> service.criar(tipo)));
    }
}
