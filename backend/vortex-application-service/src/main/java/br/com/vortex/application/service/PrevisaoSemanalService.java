package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.PrevisaoSemanalDTO;
import br.com.vortex.application.exception.ParametroInvalidoException;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.model.PrevisaoSemanal;
import br.com.vortex.application.model.PrevisaoSemanal.Chave;
import br.com.vortex.application.repository.PrevisaoSemanalRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Previsões semanais de demanda, geradas por um modelo de fora e guardadas aqui.
 */
@Service
public class PrevisaoSemanalService {

    static final int MAXIMO_DE_SEMANAS = 52;

    /** A ordem em que as linhas são gravadas: com cada lote na sua, dois simultâneos esperariam um pelo outro. */
    private static final Comparator<PrevisaoSemanalDTO> EM_ORDEM =
            Comparator.comparing(PrevisaoSemanalDTO::semana).thenComparing(PrevisaoSemanalDTO::modelo)
                    .thenComparing(PrevisaoSemanalDTO::produtoId);

    private final PrevisaoSemanalRepository previsaoSemanalRepository;
    private final ProdutoRepository produtoRepository;
    private final TransactionTemplate transacao;

    public PrevisaoSemanalService(PrevisaoSemanalRepository previsaoSemanalRepository,
                                  ProdutoRepository produtoRepository,
                                  PlatformTransactionManager transactionManager) {
        this.previsaoSemanalRepository = previsaoSemanalRepository;
        this.produtoRepository = produtoRepository;
        this.transacao = new TransactionTemplate(transactionManager);
    }

    /**
     * Grava as previsões, todas ou nenhuma. A que já existe para o produto, a semana e o modelo recebe os valores novos.
     *
     * <p>Sem {@code @Transactional} de propósito, como em {@link ReposicaoService#repor}: outro lote com as mesmas
     * previsões viola o UNIQUE, e a exclusão de um produto no meio, a chave estrangeira ou o UPDATE. A falha condena a
     * transação, e a segunda tentativa precisa de uma nova, em que o que o outro gravou ou apagou já aparece.
     *
     * @param lote as previsões, já validadas e sem chave repetida
     * @throws ResourceNotFoundException se um dos produtos não existir; nada é gravado
     */
    public void gravar(List<PrevisaoSemanalDTO> lote) {
        try {
            transacao.executeWithoutResult(status -> gravarOuAtualizar(lote));
        } catch (DataIntegrityViolationException | ConcurrencyFailureException _) {
            transacao.executeWithoutResult(status -> gravarOuAtualizar(lote));
        }
    }

    private void gravarOuAtualizar(List<PrevisaoSemanalDTO> recebido) {
        exigirProdutos(recebido.stream().map(PrevisaoSemanalDTO::produtoId).collect(Collectors.toSet()));
        List<PrevisaoSemanalDTO> lote = recebido.stream().sorted(EM_ORDEM).toList();
        Map<Chave, PrevisaoSemanal> gravadas = jaGravadas(lote);

        List<PrevisaoSemanal> novas = new ArrayList<>();
        for (PrevisaoSemanalDTO dto : lote) {
            PrevisaoSemanal previsao = gravadas.get(dto.chave());
            if (previsao == null) {
                previsao = new PrevisaoSemanal(produtoRepository.getReferenceById(dto.produtoId()), dto.semana(), dto.modelo());
                novas.add(previsao);
            }
            previsao.prever(dto.quantidadePrevista(), dto.limiteInferior(), dto.limiteSuperior(), dto.geradoEm());
        }
        previsaoSemanalRepository.saveAllAndFlush(novas);
    }

    private void exigirProdutos(Set<Long> produtos) {
        Set<Long> existentes = produtoRepository.buscarIdsExistentes(produtos);
        produtos.stream().filter(id -> !existentes.contains(id)).min(Comparator.naturalOrder()).ifPresent(id -> {
            throw new ResourceNotFoundException("Produto", "id", id);
        });
    }

    /**
     * As previsões do lote que já existem, e só elas: uma consulta por semana e modelo, que num lote comum são poucos. Uma
     * consulta só, com os produtos, as semanas e os modelos em separado, traria o cruzamento dos três, que chega a
     * centenas de milhares de linhas.
     */
    private Map<Chave, PrevisaoSemanal> jaGravadas(List<PrevisaoSemanalDTO> emOrdem) {
        Map<SemanaEModelo, Set<Long>> grupos = emOrdem.stream().collect(Collectors.groupingBy(
                dto -> new SemanaEModelo(dto.semana(), dto.modelo()), LinkedHashMap::new,
                Collectors.mapping(PrevisaoSemanalDTO::produtoId, Collectors.toSet())));
        Map<Chave, PrevisaoSemanal> gravadas = new HashMap<>();
        grupos.forEach((grupo, produtos) -> previsaoSemanalRepository
                .findBySemanaAndModeloAndProdutoIdInOrderByProdutoId(grupo.semana(), grupo.modelo(), produtos)
                .forEach(previsao -> gravadas.put(previsao.chave(), previsao)));
        return gravadas;
    }

    private record SemanaEModelo(LocalDate semana, String modelo) {
    }

    /**
     * Uma página das previsões de um produto, da semana atual em diante.
     *
     * @param produtoId id do produto
     * @param semanas quantas semanas, contando a atual, de 1 a {@value #MAXIMO_DE_SEMANAS}
     * @param pageable página, tamanho e ordenação
     * @return Página de previsões; mais de um modelo pode ter previsto a mesma semana
     * @throws ParametroInvalidoException se {@code semanas} estiver fora do intervalo
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @Transactional(readOnly = true)
    public Page<PrevisaoSemanalDTO> buscar(Long produtoId, int semanas, Pageable pageable) {
        if (semanas < 1 || semanas > MAXIMO_DE_SEMANAS) {
            throw new ParametroInvalidoException("O parâmetro 'semanas' deve ficar entre 1 e " + MAXIMO_DE_SEMANAS);
        }
        exigirProdutos(Set.of(produtoId));
        LocalDate atual = LocalDate.now(BusinessTime.ZONE).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));

        return previsaoSemanalRepository.findByProdutoIdAndSemanaBetween(
                produtoId, atual, atual.plusWeeks(semanas - 1L), Paginacao.comDesempatePorId(pageable)).map(PrevisaoSemanalService::mapToDTO);
    }

    private static PrevisaoSemanalDTO mapToDTO(PrevisaoSemanal previsao) {
        return new PrevisaoSemanalDTO(previsao.getProduto().getId(), previsao.getSemana(), previsao.getQuantidadePrevista(),
                previsao.getLimiteInferior(), previsao.getLimiteSuperior(), previsao.getModelo(), previsao.getGeradoEm());
    }
}
