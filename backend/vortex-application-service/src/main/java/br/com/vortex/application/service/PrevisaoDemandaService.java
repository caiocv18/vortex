package br.com.vortex.application.service;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.dto.PrevisaoDemandaDTO;
import br.com.vortex.application.dto.ResumoSaidasDTO;
import br.com.vortex.application.exception.ResourceNotFoundException;
import br.com.vortex.application.repository.MovimentoEstoqueRepository;
import br.com.vortex.application.repository.ProdutoRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * Previsão de demanda por média móvel das saídas. É a fonte provisória: o resultado traz {@code fonte}, para quem
 * consome saber quando ela mudar.
 */
@Service
public class PrevisaoDemandaService {

    static final int JANELA_DIAS = 28;
    static final String FONTE = "media_movel";

    private final ProdutoRepository produtoRepository;
    private final MovimentoEstoqueRepository movimentoEstoqueRepository;

    public PrevisaoDemandaService(ProdutoRepository produtoRepository,
                                  MovimentoEstoqueRepository movimentoEstoqueRepository) {
        this.produtoRepository = produtoRepository;
        this.movimentoEstoqueRepository = movimentoEstoqueRepository;
    }

    /**
     * Média diária de unidades que saíram nos últimos {@value #JANELA_DIAS} dias. Dia sem saída conta como zero.
     *
     * @param produtoId id do produto
     * @return a previsão; média zero se não houve saída na janela
     * @throws ResourceNotFoundException se o produto não for encontrado
     */
    @Transactional(readOnly = true)
    public PrevisaoDemandaDTO prever(Long produtoId) {
        if (!produtoRepository.existsById(produtoId)) {
            throw new ResourceNotFoundException("Produto", "id", produtoId);
        }
        ResumoSaidasDTO saidas = movimentoEstoqueRepository.resumirSaidasDesde(
                produtoId, LocalDateTime.now(BusinessTime.ZONE).minusDays(JANELA_DIAS));
        BigDecimal mediaDiaria = BigDecimal.valueOf(saidas.unidades())
                .divide(BigDecimal.valueOf(JANELA_DIAS), 2, RoundingMode.HALF_UP);

        return new PrevisaoDemandaDTO(produtoId, mediaDiaria, JANELA_DIAS, FONTE,
                saidas.movimentos(), saidas.primeira(), saidas.ultima());
    }
}
