package br.com.vortex.alerting.domain

/**
 * The alert rule, free of Spring and of the database.
 *
 * An alert fires when a movement crosses a threshold downwards, not on every movement below it: a product
 * already under its minimum does not raise a new alert on each sale. Reaching zero is its own crossing, so a
 * product that was already low still raises [NivelAlerta.ESGOTADO] when it runs out.
 */
object AvaliadorEstoque {
    fun avaliar(
        estoqueAnterior: Int,
        estoqueAtual: Int,
        quantidadeMinima: Int,
    ): NivelAlerta? =
        when {
            estoqueAtual <= 0 && estoqueAnterior > 0 -> NivelAlerta.ESGOTADO
            estoqueAtual in 1 until quantidadeMinima && estoqueAnterior >= quantidadeMinima -> NivelAlerta.ABAIXO_DO_MINIMO
            else -> null
        }
}
