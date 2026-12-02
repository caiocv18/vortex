package br.com.vortex.application.repository;

import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Repository para a entidade MovimentoEstoque.
 */
@Repository
public interface MovimentoEstoqueRepository extends JpaRepository<MovimentoEstoque, Long>,
        JpaSpecificationExecutor<MovimentoEstoque> {

    /**
     * Uma página de movimentos filtrada pela {@link Specification} (ver {@link MovimentoEstoqueSpecifications}),
     * com o produto e o tipo dele no mesmo SELECT: a lista mostra a descrição do produto, e sem o grafo cada
     * produto distinto da página custaria um SELECT a mais (os {@code @ManyToOne} são EAGER).
     *
     * @param spec filtro; {@code Specification.unrestricted()} traz todos
     * @param pageable página, tamanho e ordenação
     * @return Página de movimentos
     */
    @Override
    @EntityGraph(attributePaths = {"produto", "produto.tipoProduto"})
    Page<MovimentoEstoque> findAll(Specification<MovimentoEstoque> spec, Pageable pageable);

    /**
     * Busca movimentos de estoque por produto.
     * 
     * @param produto Produto
     * @return Lista de movimentos de estoque do produto informado
     */
    List<MovimentoEstoque> findByProduto(Produto produto);
    
    /**
     * Busca movimentos de estoque por produto e tipo de movimentação.
     * 
     * @param produto Produto
     * @param tipoMovimentacao Tipo de movimentação
     * @return Lista de movimentos de estoque do produto e tipo informados
     */
    List<MovimentoEstoque> findByProdutoAndTipoMovimentacao(Produto produto, TipoMovimentacao tipoMovimentacao);
    
    /**
     * Busca movimentos de estoque por ID do produto.
     * 
     * @param produtoId ID do produto
     * @return Lista de movimentos de estoque do produto informado
     */
    List<MovimentoEstoque> findByProdutoId(Long produtoId);
    
    /**
     * Verifica se existem movimentos de estoque associados a um produto.
     * 
     * @param produto Produto
     * @return true se existirem movimentos associados, false caso contrário
     */
    boolean existsByProduto(Produto produto);
}