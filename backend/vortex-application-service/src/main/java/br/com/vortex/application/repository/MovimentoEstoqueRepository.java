package br.com.vortex.application.repository;

import br.com.vortex.application.dto.ResumoSaidasDTO;
import br.com.vortex.application.model.MovimentoEstoque;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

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

    /**
     * Trava a linha do movimento até o fim da transação e devolve o id do produto dele, sem carregar nenhum dos dois: é
     * com ele que se trava o produto antes de ler o movimento (ver {@link ProdutoRepository#buscarParaAtualizar}).
     *
     * <p>Sem a trava, uma troca de produto simultânea deixaria este id velho, e quem chama mexeria no saldo de um
     * produto que não travou. Nativa porque um {@code @Lock} na entidade carregaria o produto, que é EAGER, antes da
     * trava dele.
     *
     * @param id id do movimento
     * @return id do produto; vazio se o movimento não existe
     */
    @Query(value = "SELECT produto_id FROM movimento_estoque WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Long> travarEBuscarProdutoId(@Param("id") Long id);

    /**
     * Marca uma operação da fila como já processada, na transação de quem grava o movimento dela: se ele falhar, a marca
     * sai junto. Duas entregas simultâneas não passam as duas, porque a segunda espera o fim da primeira.
     *
     * <p>Só o PostgreSQL tem o {@code ON CONFLICT}. No H2 e no Oracle o Hibernate absorve a violação da chave, e antes
     * disso a escreve no log em WARN: numa repetida, é o esperado.
     *
     * @param operationId id da operação, que toda entrega da mesma mensagem repete
     * @param processadaEm quando
     * @return 1 se marcou agora, 0 se a operação já tinha sido processada
     */
    @Modifying
    @Query("INSERT INTO OperacaoProcessada (operationId, processadaEm) VALUES (:operationId, :processadaEm)"
            + " ON CONFLICT DO NOTHING")
    int marcarOperacao(@Param("operationId") String operationId, @Param("processadaEm") LocalDateTime processadaEm);

    /**
     * As saídas de um produto a partir de uma data, somadas e contadas no banco.
     *
     * @param produtoId ID do produto
     * @param desde início da janela, inclusive
     * @return uma linha sempre; zeros e datas nulas sem saídas
     */
    @Query("""
            SELECT new br.com.vortex.application.dto.ResumoSaidasDTO(
                       COALESCE(SUM(m.quantidadeMovimentada), 0L), COUNT(m), MIN(m.dataMovimento), MAX(m.dataMovimento))
              FROM MovimentoEstoque m
             WHERE m.produto.id = :produtoId
               AND m.tipoMovimentacao = br.com.vortex.application.model.enums.TipoMovimentacao.SAIDA
               AND m.dataMovimento >= :desde""")
    ResumoSaidasDTO resumirSaidasDesde(@Param("produtoId") Long produtoId, @Param("desde") LocalDateTime desde);
}