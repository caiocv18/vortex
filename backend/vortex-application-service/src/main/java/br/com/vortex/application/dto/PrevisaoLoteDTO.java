package br.com.vortex.application.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.ArrayList;
import java.util.List;

/**
 * Previsões gravadas juntas: ou todas, ou nenhuma. Daqui só sai o tamanho do lote: quem confere os itens é o
 * {@code ValidadorDoLote} do controller, que para nos primeiros erros. Um {@code @Valid} na lista juntaria os de todos.
 *
 * @param previsoes de 1 a {@value #MAXIMO} previsões, sem repetir produto, semana e modelo
 */
@Schema(name = "PrevisaoLote", description = "Previsões semanais gravadas numa transação só")
public record PrevisaoLoteDTO(
        @NotEmpty(message = "O lote deve ter ao menos uma previsão")
        @Size(max = MAXIMO, message = "O lote deve ter no máximo {max} previsões")
        @JsonDeserialize(as = AteOTeto.class)
        List<PrevisaoSemanalDTO> previsoes) {

    public static final int MAXIMO = 1_000;

    /** Guarda um item além do teto, o bastante para o {@code @Size} recusar o lote, e descarta o resto enquanto o lê. */
    static class AteOTeto extends ArrayList<PrevisaoSemanalDTO> {
        @Override
        public boolean add(PrevisaoSemanalDTO previsao) {
            if (size() > MAXIMO) {
                return false;
            }
            return super.add(previsao);
        }
    }
}
