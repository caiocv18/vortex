package br.com.vortex.application.dto;

import java.time.LocalDateTime;

/**
 * Uma reposição registrada.
 *
 * @param movimentoId id da ENTRADA criada
 * @param produtoId id do produto
 * @param produtoDescricao descrição do produto
 * @param quantidade unidades repostas
 * @param saldoAtual saldo do produto no momento da resposta, em unidades
 * @param registradaEm quando a reposição foi gravada, no fuso America/Sao_Paulo
 * @param repetida verdadeiro quando a chave já tinha sido usada e nada foi gravado agora
 */
public record ReposicaoDTO(Long movimentoId, Long produtoId, String produtoDescricao, Integer quantidade,
                           Integer saldoAtual, LocalDateTime registradaEm, boolean repetida) {
}
