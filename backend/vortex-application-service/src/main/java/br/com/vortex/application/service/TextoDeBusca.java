package br.com.vortex.application.service;

import br.com.vortex.application.exception.ParametroInvalidoException;

/** O {@code q} das listas: sem espaço nas pontas, e vazio quando não filtra. */
final class TextoDeBusca {

    private TextoDeBusca() {
    }

    /** O PostgreSQL recusa o caractere nulo até numa consulta, e a lista responderia 500. */
    static String trecho(String q) {
        String trecho = q == null ? "" : q.strip();
        if (trecho.indexOf('\0') >= 0) {
            throw new ParametroInvalidoException("O parâmetro 'q' não pode ter o caractere nulo");
        }
        return trecho;
    }
}
