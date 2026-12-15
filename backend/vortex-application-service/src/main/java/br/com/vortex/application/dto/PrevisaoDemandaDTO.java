package br.com.vortex.application.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Demanda diária prevista de um produto, com o que é preciso para julgar se o número vale alguma coisa.
 *
 * @param produtoId id do produto
 * @param mediaDiaria unidades por dia, com duas casas
 * @param janelaDias tamanho da janela, em dias corridos até agora
 * @param fonte método que gerou o número ({@code media_movel})
 * @param saidasNaJanela número de movimentos de saída na janela
 * @param primeiraSaida primeira saída da janela, no fuso de negócio; nula sem saídas
 * @param ultimaSaida última saída da janela, no fuso de negócio; nula sem saídas
 */
public record PrevisaoDemandaDTO(Long produtoId, BigDecimal mediaDiaria, int janelaDias, String fonte,
                                 Long saidasNaJanela, LocalDateTime primeiraSaida, LocalDateTime ultimaSaida) {
}
