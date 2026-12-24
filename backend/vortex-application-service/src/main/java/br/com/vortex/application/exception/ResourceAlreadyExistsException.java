package br.com.vortex.application.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Gravação recusada porque já existe um recurso com o valor que tem de ser único. A mensagem vai inteira para quem
 * chamou, então diz qual valor se repetiu e nunca leva detalhe do banco.
 */
@ResponseStatus(HttpStatus.CONFLICT)
public class ResourceAlreadyExistsException extends RuntimeException {

    public ResourceAlreadyExistsException(String message) {
        super(message);
    }
}
