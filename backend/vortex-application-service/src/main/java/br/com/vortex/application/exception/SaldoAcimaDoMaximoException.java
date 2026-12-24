package br.com.vortex.application.exception;

/**
 * Soma que passaria do maior saldo que a coluna guarda, um INTEGER. A mensagem é escrita para quem pediu a soma.
 */
public class SaldoAcimaDoMaximoException extends RuntimeException {

    public SaldoAcimaDoMaximoException(Long produtoId, int emEstoque, long soma) {
        super(String.format("O saldo do produto ID %d passaria do máximo. Em estoque: %d, a somar: %d, máximo: %d",
                produtoId, emEstoque, soma, Integer.MAX_VALUE));
    }
}
