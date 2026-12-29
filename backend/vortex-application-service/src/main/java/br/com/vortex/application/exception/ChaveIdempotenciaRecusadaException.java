package br.com.vortex.application.exception;

/**
 * A chave de idempotência já foi usada, e repetir o movimento dela não é o que o pedido quer. A mensagem vai inteira para
 * quem chamou, inclusive para a tela, então diz o que a chave gravou e o que fazer.
 */
public class ChaveIdempotenciaRecusadaException extends RuntimeException {

    public ChaveIdempotenciaRecusadaException(String message) {
        super(message);
    }
}
