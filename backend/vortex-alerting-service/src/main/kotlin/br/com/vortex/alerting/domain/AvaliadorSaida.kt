package br.com.vortex.alerting.domain

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The rule for an unusual withdrawal, free of Spring and of the database: more than the mean of the product's
 * latest withdrawals plus a number of standard deviations.
 */
object AvaliadorSaida {
    /**
     * The largest withdrawal that is still usual, or `null` when [historico] has fewer than [minimoHistorico]
     * withdrawals. The deviation counts as at least one unit: a product that always leaves in the same quantity
     * would otherwise raise an alert for a single extra unit.
     */
    fun limite(
        historico: List<Int>,
        minimoHistorico: Int,
        fator: Double,
    ): Int? {
        if (historico.size < minimoHistorico) return null
        val media = historico.average()
        val desvio = sqrt(historico.map { (it - media) * (it - media) }.average())
        return floor(media + fator * max(desvio, DESVIO_MINIMO)).toInt()
    }

    private const val DESVIO_MINIMO = 1.0
}
