package br.com.vortex.application.chat;

/** O {@link SqlGuard} recusou a consulta. A mensagem diz o motivo, para quem a escreveu poder corrigi-la. */
public class ConsultaRecusadaException extends RuntimeException {

    public ConsultaRecusadaException(String motivo) {
        super(motivo);
    }

    public ConsultaRecusadaException(String motivo, Throwable causa) {
        super(motivo, causa);
    }
}
