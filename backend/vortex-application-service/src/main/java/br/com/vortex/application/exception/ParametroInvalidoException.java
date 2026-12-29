package br.com.vortex.application.exception;

/**
 * Parâmetro de consulta ou cabeçalho recusado. A mensagem é escrita para quem chamou corrigir a chamada.
 */
public class ParametroInvalidoException extends RuntimeException {

    public ParametroInvalidoException(String message) {
        super(message);
    }
}
