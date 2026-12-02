package br.com.vortex.application.service;

import br.com.vortex.application.dto.LucroPorProdutoDTO;
import br.com.vortex.application.dto.ProdutoPorTipoDTO;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Serviço para operações relacionadas a relatórios.
 *
 * <p>Cada relatório é uma consulta de projeção do {@link ProdutoRepository}, com as somas e contagens feitas no
 * banco: antes eram uma consulta por produto (1 + 2N + T no lucro, 2 + N por tipo; ver
 * docs/performance/n-plus-one.md). {@code RelatorioServiceQueryCountTest} trava o número de consultas.
 */
@Service
public class RelatorioService {

    private final ProdutoRepository produtoRepository;
    private final TipoProdutoRepository tipoProdutoRepository;

    public RelatorioService(ProdutoRepository produtoRepository, TipoProdutoRepository tipoProdutoRepository) {
        this.produtoRepository = produtoRepository;
        this.tipoProdutoRepository = tipoProdutoRepository;
    }

    /**
     * Gera relatório de produtos por tipo, em duas consultas: a existência do tipo e a projeção.
     *
     * @param tipoProdutoId ID do tipo de produto
     * @return Lista de DTOs com informações dos produtos do tipo especificado, em ordem de id
     * @throws ResourceNotFoundException se o tipo de produto não for encontrado
     */
    @Transactional(readOnly = true)
    public List<ProdutoPorTipoDTO> gerarRelatorioProdutosPorTipo(Long tipoProdutoId) {
        if (!tipoProdutoRepository.existsById(tipoProdutoId)) {
            throw new ResourceNotFoundException("TipoProduto", "id", tipoProdutoId);
        }
        return produtoRepository.produtosPorTipo(tipoProdutoId);
    }

    /**
     * Gera relatório de lucro por produto, numa consulta.
     *
     * @return Lista de DTOs com informações de lucro por produto, em ordem de id
     */
    @Transactional(readOnly = true)
    public List<LucroPorProdutoDTO> gerarRelatorioLucroPorProduto() {
        return produtoRepository.lucroPorProduto();
    }
}
