package br.com.vortex.application.dto;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** O resto da validação do lote está na porta HTTP, no {@code PrevisaoSemanalH2IntegrationTest}. */
class PrevisaoLoteDTOTest {

    /** A resposta é a mesma com ou sem o corte; o que muda é a memória, e um corpo de 1 MB tem uns 350 mil itens vazios. */
    @Test
    void aLeituraGuardaSoUmItemAlemDoTeto() {
        String corpo = "{\"previsoes\":[" + "{},".repeat(PrevisaoLoteDTO.MAXIMO * 2) + "{}]}";

        PrevisaoLoteDTO lote = JsonMapper.builder().build().readValue(corpo, PrevisaoLoteDTO.class);

        assertThat(lote.previsoes()).hasSize(PrevisaoLoteDTO.MAXIMO + 1);
    }
}
