package br.com.vortex.application.exception;

/**
 * Parâmetro de consulta que o serviço recusou. A mensagem é escrita para quem chamou corrigir a chamada.
 */
public class ParametroInvalidoException extends RuntimeException {

    public ParametroInvalidoException(String message) {
        super(message);
    }
}
