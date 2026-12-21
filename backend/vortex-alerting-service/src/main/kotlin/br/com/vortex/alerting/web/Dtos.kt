package br.com.vortex.alerting.web

import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.Notificacao
import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.StatusAlerta
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import java.time.Instant

/** A body without quantidadeMinima fails to bind (non-null type) and answers 400, like an out-of-range value. */
data class DefinirRegraRequest(
    @field:Min(0)
    @field:Max(QUANTIDADE_MAXIMA)
    val quantidadeMinima: Int,
)

data class RegraResponse(
    val produtoId: Long,
    val quantidadeMinima: Int,
    val atualizadaEm: Instant,
)

data class AlertaResponse(
    val id: Long,
    val movimentoId: Long,
    val produtoId: Long,
    val produtoDescricao: String?,
    val estoqueAtual: Int,
    val quantidadeMinima: Int,
    val nivel: NivelAlerta,
    val status: StatusAlerta,
    val criadoEm: Instant,
    val reconhecidoEm: Instant?,
    val quantidadeSaida: Int?,
    val limiteSaida: Int?,
    val notificacao: Notificacao,
    val notificadoEm: Instant?,
)

fun RegraEstoqueMinimo.paraResponse() = RegraResponse(produtoId, quantidadeMinima, atualizadaEm)

fun AlertaEstoque.paraResponse() =
    AlertaResponse(
        // Always set here: responses are built only from alerts that came out of the repository
        id = id!!,
        movimentoId = movimentoId,
        produtoId = produtoId,
        produtoDescricao = produtoDescricao,
        estoqueAtual = estoqueAtual,
        quantidadeMinima = quantidadeMinima,
        nivel = nivel,
        status = status,
        criadoEm = criadoEm,
        reconhecidoEm = reconhecidoEm,
        quantidadeSaida = quantidadeSaida,
        limiteSaida = limiteSaida,
        notificacao = notificacao,
        notificadoEm = notificadoEm,
    )

private const val QUANTIDADE_MAXIMA = 1_000_000L
