package br.com.vortex.application.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Exclusão recusada porque outros registros ainda usam o recurso. A mensagem vai inteira para quem chamou, então diz o
 * motivo e nunca leva detalhe do banco.
 */
@ResponseStatus(HttpStatus.CONFLICT)
public class ResourceInUseException extends RuntimeException {

    public ResourceInUseException(String message) {
        super(message);
    }
}
