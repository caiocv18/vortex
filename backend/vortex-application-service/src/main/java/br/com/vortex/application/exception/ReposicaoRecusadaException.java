package br.com.vortex.application.exception;

/**
 * Reposição que o serviço recusou. A mensagem vai inteira para o cliente MCP, então é escrita para quem chamou
 * corrigir a chamada e nunca leva detalhe interno.
 */
public class ReposicaoRecusadaException extends RuntimeException {

    public ReposicaoRecusadaException(String message) {
        super(message);
    }
}
