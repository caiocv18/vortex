package br.com.vortex.application.controller;

import br.com.vortex.application.dto.PrevisaoLoteDTO;
import br.com.vortex.application.dto.PrevisaoSemanalDTO;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.util.List;

/**
 * Valida um lote de previsões por partes: o tamanho, os itens e, se todos servem, a repetição. Para no item em que chega a
 * {@value #MAXIMO_DE_ERROS} erros: 1.000 itens vazios cabem em 3 KB, e os 7.000 erros deles ocupavam 7 MB por pedido.
 *
 * @param anotacoes o validador das anotações do Bean Validation
 */
record ValidadorDoLote(Validator anotacoes) implements Validator {

    static final int MAXIMO_DE_ERROS = 20;

    @Override
    public boolean supports(Class<?> tipo) {
        return PrevisaoLoteDTO.class.isAssignableFrom(tipo);
    }

    @Override
    public void validate(Object lote, Errors erros) {
        anotacoes.validate(lote, erros);
        if (erros.hasErrors()) {
            return;
        }
        List<PrevisaoSemanalDTO> previsoes = ((PrevisaoLoteDTO) lote).previsoes();
        for (int i = 0; i < previsoes.size() && erros.getErrorCount() < MAXIMO_DE_ERROS; i++) {
            validarItem(previsoes.get(i), "previsoes[" + i + "]", erros);
        }
        // Com dois valores para a mesma chave não há como saber qual vale, e o UNIQUE recusaria o lote com um 500
        if (!erros.hasErrors() && temRepeticao(previsoes)) {
            erros.rejectValue("previsoes", "SemRepeticao",
                    "O lote tem mais de uma previsão para o mesmo produto, semana e modelo");
        }
    }

    private void validarItem(PrevisaoSemanalDTO previsao, String caminho, Errors erros) {
        if (previsao == null) {
            erros.rejectValue(caminho, "NotNull", "A previsão não pode ser nula");
            return;
        }
        erros.pushNestedPath(caminho);
        anotacoes.validate(previsao, erros);
        erros.popNestedPath();
    }

    private static boolean temRepeticao(List<PrevisaoSemanalDTO> previsoes) {
        return previsoes.stream().map(PrevisaoSemanalDTO::chave).distinct().count() < previsoes.size();
    }
}
