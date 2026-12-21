package br.com.vortex.alerting.evento

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

/**
 * The part of the app's MovimentoEstoqueEventDTO (topic vortex.movimento.estoque) that the alert needs. The
 * app also sends values, profit and dates; unknown fields are ignored so the app can add fields freely. The
 * nullable types say what the producer does not guarantee; [MovimentoEstoqueListener] rejects an event
 * without the four numbers.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class MovimentoEstoqueEvento(
    val eventType: String? = null,
    val movimentoId: Long? = null,
    val produtoId: Long? = null,
    val produtoDescricao: String? = null,
    val estoqueAnterior: Int? = null,
    val estoqueAtual: Int? = null,
    val tipoMovimentacao: String? = null,
    val quantidadeMovimentada: Int? = null,
)
