package br.com.vortex.application.dto;

import br.com.vortex.application.config.BusinessTime;
import br.com.vortex.application.model.PrevisaoSemanal;
import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.util.StdConverter;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * A demanda prevista de um produto numa semana, na ida e na volta.
 *
 * @param produtoId id do produto
 * @param semana a segunda-feira em que a semana começa, a no máximo {@value #ANOS} anos de hoje
 * @param quantidadePrevista unidades previstas para a semana inteira
 * @param limiteInferior o menor valor provável; pode ser negativo, porque é o intervalo do modelo que passa do zero
 * @param limiteSuperior o maior valor provável
 * @param modelo quem previu, por exemplo o nome e a versão do modelo
 * @param geradoEm quando o modelo rodou, nos últimos {@value #ANOS} anos. É um instante, com fuso: quem gera costuma
 *                 estar em UTC, e o app, não
 */
@Schema(name = "PrevisaoSemanal", description = "A demanda prevista de um produto numa semana")
public record PrevisaoSemanalDTO(
        @NotNull(message = "O produto é obrigatório")
        @Schema(description = "ID do produto", example = "1")
        Long produtoId,

        @NotNull(message = "A semana é obrigatória")
        @Schema(description = "Segunda-feira em que a semana começa", example = "2027-01-04")
        LocalDate semana,

        @NotNull(message = "A quantidade prevista é obrigatória")
        @PositiveOrZero(message = "A quantidade prevista não pode ser negativa")
        @CabeNaColuna(message = "A quantidade prevista" + CabeNaColuna.LIMITE)
        @Schema(description = "Unidades previstas para a semana, com até 2 casas decimais", example = "12.50")
        BigDecimal quantidadePrevista,

        @NotNull(message = "O limite inferior é obrigatório")
        @CabeNaColuna(message = "O limite inferior" + CabeNaColuna.LIMITE)
        @Schema(description = "Menor valor provável; pode ser negativo", example = "8.00")
        BigDecimal limiteInferior,

        @NotNull(message = "O limite superior é obrigatório")
        @CabeNaColuna(message = "O limite superior" + CabeNaColuna.LIMITE)
        @Schema(description = "Maior valor provável", example = "17.00")
        BigDecimal limiteSuperior,

        @NotBlank(message = "O modelo é obrigatório")
        @Size(min = 1, max = PrevisaoSemanal.TAMANHO_DO_MODELO, message = "O modelo deve ter de {min} a {max} caracteres")
        @Pattern(regexp = SemCaractereNulo.REGEX, message = "O modelo não pode ter o caractere nulo")
        @Schema(description = "Quem previu", example = "arima-plus-v1")
        String modelo,

        @NotNull(message = "A data de geração é obrigatória")
        @Schema(description = "Quando o modelo rodou, com o fuso", example = "2027-01-03T09:00:00Z")
        @JsonDeserialize(converter = DataEscrita.class)
        Instant geradoEm) {

    static final int ANOS = 5;

    /** Sem ela, o Jackson leria um número como segundos desde 1970, e quem mandasse milissegundos cairia no ano 58960. */
    static class DataEscrita extends StdConverter<String, Instant> {
        @Override
        public Instant convert(String texto) {
            return Instant.parse(texto);
        }
    }

    @JsonIgnore
    @AssertTrue(message = "A semana deve ser uma segunda-feira")
    public boolean isSegundaFeira() {
        return semana == null || semana.getDayOfWeek() == DayOfWeek.MONDAY;
    }

    /** O PostgreSQL guarda menos datas do que o Java: a que não cabe lá passaria daqui e viraria um 500. */
    @JsonIgnore
    @AssertTrue(message = "A semana deve ficar a no máximo " + ANOS + " anos de hoje")
    public boolean isSemanaNoPeriodo() {
        LocalDate hoje = LocalDate.now(BusinessTime.ZONE);
        return semana == null || !semana.isBefore(hoje.minusYears(ANOS)) && !semana.isAfter(hoje.plusYears(ANOS));
    }

    /** O dia a mais é a folga para o relógio de quem gera. */
    @JsonIgnore
    @AssertTrue(message = "A data de geração deve ficar entre " + ANOS + " anos atrás e amanhã")
    public boolean isGeracaoNoPeriodo() {
        ZonedDateTime agora = ZonedDateTime.now(BusinessTime.ZONE);
        return geradoEm == null || !geradoEm.isBefore(agora.minusYears(ANOS).toInstant())
                && !geradoEm.isAfter(agora.plusDays(1).toInstant());
    }

    @JsonIgnore
    @AssertTrue(message = "A quantidade prevista deve ficar entre o limite inferior e o superior")
    public boolean isDentroDosLimites() {
        if (quantidadePrevista == null || limiteInferior == null || limiteSuperior == null) {
            return true;
        }
        return limiteInferior.compareTo(quantidadePrevista) <= 0 && quantidadePrevista.compareTo(limiteSuperior) <= 0;
    }

    public PrevisaoSemanal.Chave chave() {
        return new PrevisaoSemanal.Chave(produtoId, semana, modelo);
    }
}
