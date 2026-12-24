package br.com.vortex.application.service;

import br.com.vortex.application.dto.TipoProdutoDTO;
import br.com.vortex.application.exception.ResourceAlreadyExistsException;
import br.com.vortex.application.exception.ResourceInUseException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.TipoProduto;
import br.com.vortex.application.repository.ProdutoRepository;
import br.com.vortex.application.repository.TipoProdutoRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Serviço para operações relacionadas a TipoProduto.
 */
@Service
public class TipoProdutoService {

    private static final String TIPO_PRODUTO = "TipoProduto";

    private final TipoProdutoRepository tipoProdutoRepository;
    private final ProdutoRepository produtoRepository;

    public TipoProdutoService(TipoProdutoRepository tipoProdutoRepository, ProdutoRepository produtoRepository) {
        this.tipoProdutoRepository = tipoProdutoRepository;
        this.produtoRepository = produtoRepository;
    }

    /**
     * Cria um novo tipo de produto.
     *
     * @param tipoProdutoDTO DTO com os dados do tipo de produto
     * @return DTO do tipo de produto criado
     * @throws ResourceAlreadyExistsException se já houver um tipo de produto com o nome
     */
    @Transactional
    @CacheEvict(value = "produto-types", allEntries = true)
    public TipoProdutoDTO criar(TipoProdutoDTO tipoProdutoDTO) {
        String nome = tipoProdutoDTO.getNome();
        if (tipoProdutoRepository.existsByNome(nome)) {
            throw nomeRepetido(nome);
        }

        TipoProduto tipoProduto = new TipoProduto();
        tipoProduto.setNome(nome);

        return mapToDTO(gravar(tipoProduto));
    }

    /**
     * Busca todos os tipos de produto (cached para dados estáticos).
     *
     * @return Lista de DTOs dos tipos de produto
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "produto-types")
    public List<TipoProdutoDTO> buscarTodos() {
        List<TipoProduto> tiposProduto = tipoProdutoRepository.findAll(Sort.by("nome"));

        // ArrayList, não Stream.toList(): o resultado vai para o cache Redis, e o serializer JSON do
        // Spring Data Redis não grava o tipo de classes finais do JDK (como a lista de toList()),
        // então ela era gravada mas não podia ser lida de volta.
        return tiposProduto.stream()
                .map(this::mapToDTO)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Busca um tipo de produto pelo ID.
     *
     * @param id ID do tipo de produto
     * @return DTO do tipo de produto
     * @throws ResourceNotFoundException se o tipo de produto não for encontrado
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "produto-types", key = "#id")
    public TipoProdutoDTO buscarPorId(Long id) {
        TipoProduto tipoProduto = tipoProdutoRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(TIPO_PRODUTO, "id", id));
        
        return mapToDTO(tipoProduto);
    }

    /**
     * Atualiza um tipo de produto.
     *
     * @param id ID do tipo de produto
     * @param tipoProdutoDTO DTO com os novos dados do tipo de produto
     * @return DTO do tipo de produto atualizado
     * @throws ResourceNotFoundException se o tipo de produto não for encontrado
     * @throws ResourceAlreadyExistsException se outro tipo de produto já tiver o nome
     */
    @Transactional
    @CacheEvict(value = "produto-types", allEntries = true)
    public TipoProdutoDTO atualizar(Long id, TipoProdutoDTO tipoProdutoDTO) {
        TipoProduto tipoProduto = tipoProdutoRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(TIPO_PRODUTO, "id", id));
        
        // A pergunta vem antes do setNome: com o nome já trocado, o Hibernate mandaria o UPDATE antes da consulta
        String nome = tipoProdutoDTO.getNome();
        if (tipoProdutoRepository.existsByNomeAndIdNot(nome, id)) {
            throw nomeRepetido(nome);
        }

        tipoProduto.setNome(nome);

        return mapToDTO(gravar(tipoProduto));
    }

    /**
     * A gravação vai ao banco dentro do método, e não no commit, enquanto ainda dá para dizer o que aconteceu desde a
     * pergunta: outro tipo gravado com o mesmo nome esbarra no UNIQUE, e um tipo apagado não deixa linha para alterar.
     */
    private TipoProduto gravar(TipoProduto tipoProduto) {
        try {
            return tipoProdutoRepository.saveAndFlush(tipoProduto);
        } catch (DataIntegrityViolationException e) {
            throw ConstraintViolations.isUnique(e) ? nomeRepetido(tipoProduto.getNome()) : e;
        } catch (OptimisticLockingFailureException _) {
            throw new ResourceNotFoundException(TIPO_PRODUTO, "id", tipoProduto.getId());
        }
    }

    private static ResourceAlreadyExistsException nomeRepetido(String nome) {
        return new ResourceAlreadyExistsException("Já existe um tipo de produto com o nome '" + nome + "'");
    }

    /**
     * Exclui um tipo de produto.
     *
     * <p>O DELETE vai ao banco dentro do método, e não no commit, enquanto ainda dá para dizer o que aconteceu desde a
     * pergunta: um produto gravado nesse meio esbarra na chave estrangeira, e o tipo está em uso; outra exclusão não
     * deixa linha para apagar, e ele não existe mais.
     *
     * @param id ID do tipo de produto
     * @throws ResourceNotFoundException se o tipo de produto não for encontrado
     * @throws ResourceInUseException se houver produtos associados ao tipo de produto
     */
    @Transactional
    @CacheEvict(value = "produto-types", allEntries = true)
    public void excluir(Long id) {
        TipoProduto tipoProduto = tipoProdutoRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(TIPO_PRODUTO, "id", id));
        
        if (produtoRepository.existsByTipoProduto(tipoProduto)) {
            throw tipoEmUso();
        }
        
        try {
            tipoProdutoRepository.delete(tipoProduto);
            tipoProdutoRepository.flush();
        } catch (DataIntegrityViolationException _) {
            throw tipoEmUso();
        } catch (OptimisticLockingFailureException _) {
            throw new ResourceNotFoundException(TIPO_PRODUTO, "id", id);
        }
    }

    private static ResourceInUseException tipoEmUso() {
        return new ResourceInUseException("Não é possível excluir um tipo de produto que possui produtos associados");
    }

    /**
     * Converte uma entidade TipoProduto para um DTO.
     *
     * @param tipoProduto Entidade TipoProduto
     * @return DTO do tipo de produto
     */
    private TipoProdutoDTO mapToDTO(TipoProduto tipoProduto) {
        TipoProdutoDTO tipoProdutoDTO = new TipoProdutoDTO();
        tipoProdutoDTO.setId(tipoProduto.getId());
        tipoProdutoDTO.setNome(tipoProduto.getNome());
        
        return tipoProdutoDTO;
    }
}