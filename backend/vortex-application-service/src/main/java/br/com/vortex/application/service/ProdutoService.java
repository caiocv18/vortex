package br.com.vortex.application.service;

import br.com.vortex.application.dto.ProdutoDTO;
import br.com.vortex.application.dto.SaldoProdutoDTO;
import br.com.vortex.application.exception.ResourceInUseException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.Produto;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serviço para operações relacionadas a Produto.
 */
@Service
@Slf4j
public class ProdutoService {

    private static final String PRODUTO = "Produto";

    private final ProdutoRepository produtoRepository;
    private final TipoProdutoRepository tipoProdutoRepository;
    private final MovimentoEstoqueRepository movimentoEstoqueRepository;

    public ProdutoService(ProdutoRepository produtoRepository, 
                         TipoProdutoRepository tipoProdutoRepository,
                         MovimentoEstoqueRepository movimentoEstoqueRepository) {
        this.produtoRepository = produtoRepository;
        this.tipoProdutoRepository = tipoProdutoRepository;
        this.movimentoEstoqueRepository = movimentoEstoqueRepository;
    }

    /**
     * Cria um novo produto.
     *
     * @param produtoDTO DTO com os dados do produto
     * @return DTO do produto criado
     * @throws ResourceNotFoundException se o tipo de produto não for encontrado
     */
    @Transactional
    // Num banco em memória os ids recomeçam a cada partida, e o Redis ainda guarda os produtos da anterior
    @CacheEvict(value = "produtos", key = "#result.id")
    public ProdutoDTO criar(ProdutoDTO produtoDTO) {
        log.debug("Iniciando criação de produto: {}", produtoDTO.getDescricao());
        
        TipoProduto tipoProduto = tipoProdutoRepository.findById(produtoDTO.getTipoProdutoId())
                .orElseThrow(() -> tipoNaoEncontrado(produtoDTO.getTipoProdutoId()));
        
        Produto produto = new Produto();
        produto.setDescricao(produtoDTO.getDescricao());
        produto.setValorFornecedor(produtoDTO.getValorFornecedor());
        produto.setQuantidadeEmEstoque(produtoDTO.getQuantidadeEmEstoque() != null ? 
                produtoDTO.getQuantidadeEmEstoque() : 0);
        produto.setTipoProduto(tipoProduto);
        
        Produto savedProduto = gravar(produto);
        
        log.info("Produto criado com sucesso - ID: {}, Descrição: {}", 
                savedProduto.getId(), savedProduto.getDescricao());
        
        return mapToDTO(savedProduto);
    }

    /**
     * Busca uma página de produtos, filtrada pela descrição quando há trecho. A página não passa pelo cache
     * {@code produtos}, que guarda só produto por ID: um cache de página teria de ser invalidado a cada escrita.
     *
     * @param q trecho da descrição (contém, sem diferenciar maiúsculas); nulo ou em branco não filtra
     * @param pageable página, tamanho e ordenação
     * @return Página de DTOs dos produtos
     */
    @Transactional(readOnly = true)
    public Page<ProdutoDTO> buscar(String q, Pageable pageable) {
        String trecho = TextoDeBusca.trecho(q);
        Pageable estavel = Paginacao.comDesempatePorId(pageable);
        Page<Produto> produtos = trecho.isEmpty()
                ? produtoRepository.findAll(estavel)
                : produtoRepository.findByDescricaoContainingIgnoreCase(trecho, estavel);

        return produtos.map(this::mapToDTO);
    }

    /**
     * Busca um produto pelo ID.
     *
     * @param id ID do produto
     * @return DTO do produto
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "produtos", key = "#id")
    public ProdutoDTO buscarPorId(Long id) {
        Produto produto = produtoRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(PRODUTO, "id", id));
        
        return mapToDTO(produto);
    }

    /**
     * Lê o saldo de um produto direto do banco. Não passa pelo cache {@code produtos} de {@link #buscarPorId}: cada
     * movimento o limpa, mas o saldo dali ainda fica velho até o TTL se a limpeza falhar ou se uma leitura simultânea ao
     * movimento guardar o que tinha acabado de ler.
     *
     * @param id ID do produto
     * @return saldo atual
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @Transactional(readOnly = true)
    public SaldoProdutoDTO consultarSaldo(Long id) {
        Produto produto = produtoRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(PRODUTO, "id", id));

        return new SaldoProdutoDTO(produto.getId(), produto.getDescricao(), produto.getQuantidadeEmEstoque());
    }

    /**
     * Atualiza um produto. Sem a quantidade, o saldo fica como está.
     *
     * <p>O produto é lido com trava: o UPDATE grava todas as colunas, e sem ela o saldo lido aqui apagaria o de um
     * movimento que entrasse no meio.
     *
     * @param id ID do produto
     * @param produtoDTO DTO com os novos dados do produto
     * @return DTO do produto atualizado
     * @throws ResourceNotFoundException se o produto ou o tipo de produto não for encontrado
     */
    @Transactional
    @CacheEvict(value = "produtos", key = "#id")
    public ProdutoDTO atualizar(Long id, ProdutoDTO produtoDTO) {
        log.debug("Iniciando atualização do produto ID: {}", id);
        
        Produto produto = produtoRepository.buscarParaAtualizar(id)
                .orElseThrow(() -> {
                    log.warn("Produto não encontrado para atualização: ID {}", id);
                    return new ResourceNotFoundException(PRODUTO, "id", id);
                });
        
        TipoProduto tipoProduto = tipoProdutoRepository.findById(produtoDTO.getTipoProdutoId())
                .orElseThrow(() -> tipoNaoEncontrado(produtoDTO.getTipoProdutoId()));
        
        String descricaoAnterior = produto.getDescricao();
        produto.setDescricao(produtoDTO.getDescricao());
        produto.setValorFornecedor(produtoDTO.getValorFornecedor());
        if (produtoDTO.getQuantidadeEmEstoque() != null) {
            produto.setQuantidadeEmEstoque(produtoDTO.getQuantidadeEmEstoque());
        }
        produto.setTipoProduto(tipoProduto);
        
        Produto updatedProduto = gravar(produto);
        
        log.info("Produto atualizado com sucesso - ID: {}, Descrição alterada de '{}' para '{}'", 
                id, descricaoAnterior, updatedProduto.getDescricao());
        
        return mapToDTO(updatedProduto);
    }

    /**
     * Exclui um produto.
     *
     * <p>O DELETE vai ao banco dentro do método, e não no commit, enquanto ainda dá para dizer o que aconteceu desde a
     * pergunta: um movimento gravado nesse meio esbarra na chave estrangeira, e o produto está em uso; outra exclusão
     * não deixa linha para apagar, e ele não existe mais.
     *
     * @param id ID do produto
     * @throws ResourceNotFoundException se o produto não for encontrado
     * @throws ResourceInUseException se houver movimentos de estoque associados ao produto
     */
    @Transactional
    @CacheEvict(value = "produtos", key = "#id")
    public void excluir(Long id) {
        log.debug("Iniciando exclusão do produto ID: {}", id);
        
        Produto produto = produtoRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Produto não encontrado para exclusão: ID {}", id);
                    return new ResourceNotFoundException(PRODUTO, "id", id);
                });
        
        if (movimentoEstoqueRepository.existsByProduto(produto)) {
            throw produtoEmUso(produto);
        }
        
        String descricao = produto.getDescricao();
        try {
            produtoRepository.delete(produto);
            produtoRepository.flush();
        } catch (DataIntegrityViolationException _) {
            throw produtoEmUso(produto);
        } catch (OptimisticLockingFailureException _) {
            throw new ResourceNotFoundException(PRODUTO, "id", id);
        }
        
        log.info("Produto excluído com sucesso - ID: {}, Descrição: '{}'", id, descricao);
    }

    /**
     * A gravação vai ao banco dentro do método, e não no commit: um tipo apagado depois da leitura esbarra na chave
     * estrangeira, e só aqui ainda dá para dizer que ele não existe mais.
     */
    private Produto gravar(Produto produto) {
        try {
            return produtoRepository.saveAndFlush(produto);
        } catch (DataIntegrityViolationException e) {
            throw ConstraintViolations.isForeignKey(e) ? tipoNaoEncontrado(produto.getTipoProduto().getId()) : e;
        }
    }

    private static ResourceNotFoundException tipoNaoEncontrado(Long id) {
        log.warn("Tipo de produto não encontrado: ID {}", id);
        return new ResourceNotFoundException("TipoProduto", "id", id);
    }

    private static ResourceInUseException produtoEmUso(Produto produto) {
        log.warn("Tentativa de exclusão de produto com movimentos de estoque - ID: {}, Descrição: {}",
                produto.getId(), produto.getDescricao());
        return new ResourceInUseException("Não é possível excluir um produto que possui movimentos de estoque associados");
    }

    /**
     * Converte uma entidade Produto para um DTO.
     *
     * @param produto Entidade Produto
     * @return DTO do produto
     */
    private ProdutoDTO mapToDTO(Produto produto) {
        ProdutoDTO produtoDTO = new ProdutoDTO();
        produtoDTO.setId(produto.getId());
        produtoDTO.setDescricao(produto.getDescricao());
        produtoDTO.setValorFornecedor(produto.getValorFornecedor());
        produtoDTO.setQuantidadeEmEstoque(produto.getQuantidadeEmEstoque());
        produtoDTO.setTipoProdutoId(produto.getTipoProduto().getId());
        
        return produtoDTO;
    }
}