package br.com.vortex.application.dto;

/**
 * Saldo de um produto lido do banco, sem o cache {@code produtos}.
 *
 * @param produtoId id do produto
 * @param descricao descrição do produto
 * @param quantidadeEmEstoque saldo atual, em unidades
 */
public record SaldoProdutoDTO(Long produtoId, String descricao, Integer quantidadeEmEstoque) {
}
