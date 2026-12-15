package br.com.vortex.application.dto;

import java.time.LocalDateTime;

/**
 * As saídas de um produto numa janela, agregadas no banco.
 *
 * @param unidades soma das unidades; zero sem saídas
 * @param movimentos número de movimentos de saída
 * @param primeira data da primeira saída; nula sem saídas
 * @param ultima data da última saída; nula sem saídas
 */
public record ResumoSaidasDTO(Long unidades, Long movimentos, LocalDateTime primeira, LocalDateTime ultima) {
}
