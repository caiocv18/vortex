package br.com.vortex.application.repository;

import br.com.vortex.application.dto.LucroPorProdutoDTO;
import br.com.vortex.application.dto.ProdutoPorTipoDTO;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Repository para a entidade Produto.
 */
@Repository
public interface ProdutoRepository extends JpaRepository<Produto, Long> {

    /**
     * O produto com a linha travada até o fim da transação. Quem soma ou subtrai do saldo lê por aqui: com o
     * {@code findById}, dois movimentos simultâneos partem do mesmo saldo e o último a gravar apaga o outro.
     *
     * <p>Tem de ser a primeira leitura do produto na transação: uma entidade que a sessão já carregou (o
     * {@code produto} de um movimento, que é EAGER) volta com o saldo antigo, mesmo travada.
     *
     * @param id id do produto
     * @return o produto, travado
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Produto p WHERE p.id = :id")
    Optional<Produto> buscarParaAtualizar(@Param("id") Long id);

    /**
     * Dos ids pedidos, os que são de um produto. Só a coluna do id: o tipo, que é EAGER, custaria um SELECT por tipo.
     *
     * @param ids ids a conferir
     * @return os que existem
     */
    @Query("SELECT p.id FROM Produto p WHERE p.id IN :ids")
    Set<Long> buscarIdsExistentes(@Param("ids") Set<Long> ids);

    /**
     * O relatório de lucro inteiro numa consulta: cada produto com as unidades, a receita e o lucro das suas saídas.
     *
     * <p>O filtro {@code SAIDA} fica no {@code ON} do {@code LEFT JOIN}, não no {@code WHERE}: no {@code WHERE} ele
     * tiraria do resultado o produto que nunca vendeu, que tem de sair com zero. O lucro é a soma das vendas menos a
     * soma do custo, com o valor do fornecedor de hoje, como sempre foi. Só colunas no {@code SELECT}, então os
     * {@code @ManyToOne} EAGER de {@link Produto} não disparam nenhuma consulta a mais.
     *
     * @return uma linha por produto, em ordem de id
     */
    @Query("""
            SELECT new br.com.vortex.application.dto.LucroPorProdutoDTO(
                       p.id, p.descricao,
                       COALESCE(SUM(m.quantidadeMovimentada), 0L),
                       COALESCE(SUM(m.valorVenda * m.quantidadeMovimentada), 0),
                       COALESCE(SUM(m.valorVenda * m.quantidadeMovimentada), 0)
                           - COALESCE(SUM(p.valorFornecedor * m.quantidadeMovimentada), 0))
              FROM Produto p
              LEFT JOIN MovimentoEstoque m
                ON m.produto = p
               AND m.tipoMovimentacao = br.com.vortex.application.model.enums.TipoMovimentacao.SAIDA
             GROUP BY p.id, p.descricao, p.valorFornecedor
             ORDER BY p.id""")
    List<LucroPorProdutoDTO> lucroPorProduto();

    /**
     * Os produtos de um tipo com o número de movimentos de saída de cada um, numa consulta. {@code totalSaidas} conta
     * movimentos, não unidades. Mesmo {@code LEFT JOIN} do {@link #lucroPorProduto()}.
     *
     * @param tipoProdutoId id do tipo de produto
     * @return uma linha por produto do tipo, em ordem de id; vazia se o tipo não tem produto
     */
    @Query("""
            SELECT new br.com.vortex.application.dto.ProdutoPorTipoDTO(
                       p.id, p.descricao, CAST(COUNT(m) AS Integer), p.quantidadeEmEstoque)
              FROM Produto p
              LEFT JOIN MovimentoEstoque m
                ON m.produto = p
               AND m.tipoMovimentacao = br.com.vortex.application.model.enums.TipoMovimentacao.SAIDA
             WHERE p.tipoProduto.id = :tipoProdutoId
             GROUP BY p.id, p.descricao, p.quantidadeEmEstoque
             ORDER BY p.id""")
    List<ProdutoPorTipoDTO> produtosPorTipo(@Param("tipoProdutoId") Long tipoProdutoId);

    /**
     * Uma página de produtos, com o tipo de produto no mesmo SELECT: sem o grafo, cada tipo distinto da
     * página custaria um SELECT a mais (o {@code @ManyToOne} é EAGER).
     *
     * @param pageable página, tamanho e ordenação
     * @return Página de produtos
     */
    @Override
    @EntityGraph(attributePaths = "tipoProduto")
    Page<Produto> findAll(Pageable pageable);

    /**
     * Uma página dos produtos cuja descrição contém o trecho informado, sem diferenciar maiúsculas. Os curingas
     * do LIKE ({@code %} e {@code _}) no trecho valem como texto, porque a consulta derivada os escapa.
     *
     * @param descricao trecho da descrição
     * @param pageable página, tamanho e ordenação
     * @return Página de produtos
     */
    @EntityGraph(attributePaths = "tipoProduto")
    Page<Produto> findByDescricaoContainingIgnoreCase(String descricao, Pageable pageable);

    /**
     * Busca produtos por tipo de produto.
     *
     * @param tipoProduto Tipo de produto
     * @return Lista de produtos do tipo informado
     */
    List<Produto> findByTipoProduto(TipoProduto tipoProduto);

    /**
     * Busca produtos por ID do tipo de produto.
     *
     * @param tipoProdutoId ID do tipo de produto
     * @return Lista de produtos do tipo informado
     */
    List<Produto> findByTipoProdutoId(Long tipoProdutoId);

    /**
     * Verifica se existem produtos associados a um tipo de produto.
     *
     * @param tipoProduto Tipo de produto
     * @return true se existirem produtos associados, false caso contrário
     */
    boolean existsByTipoProduto(TipoProduto tipoProduto);
}
