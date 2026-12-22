package br.com.vortex.application.dto;

/** O PostgreSQL não guarda o caractere nulo em texto: sem a recusa na validação, a gravação responde 500. */
final class SemCaractereNulo {

    static final String REGEX = "^[^\\x00]*$";

    private SemCaractereNulo() {
    }
}
