package br.com.vortex.alerting.servico

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.AvaliadorEstoque
import br.com.vortex.alerting.domain.AvaliadorSaida
import br.com.vortex.alerting.domain.MovimentoProcessado
import br.com.vortex.alerting.domain.MovimentoProcessadoRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.Notificacao
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import br.com.vortex.alerting.domain.StatusAlerta
import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/** A stock movement as the service sees it, already validated by the listener. */
data class Movimento(
    val movimentoId: Long,
    val produtoId: Long,
    val produtoDescricao: String?,
    val estoqueAnterior: Int,
    val estoqueAtual: Int,
    /** Units withdrawn, or `null` when the movement is not a withdrawal. */
    val quantidadeSaida: Int? = null,
)

/** What happened to one movement. The `when` over it is checked for exhaustiveness at compile time. */
sealed interface ResultadoProcessamento {
    data class Criado(
        val alertas: List<AlertaEstoque>,
    ) : ResultadoProcessamento

    data object SemAlerta : ResultadoProcessamento

    data object Duplicado : ResultadoProcessamento
}

class AlertaNaoEncontradoException(
    id: Long,
) : RuntimeException("Alerta $id não encontrado")

@Service
class AlertaService(
    private val alertas: AlertaEstoqueRepository,
    private val regras: RegraEstoqueMinimoRepository,
    private val processados: MovimentoProcessadoRepository,
    private val properties: AlertingProperties,
    private val clock: Clock,
) {
    /**
     * Handles one movement exactly once. The movement is marked as processed in the same transaction as the
     * alerts, so a crash between the two leaves neither, and the redelivery tries again. The alerts are born
     * waiting for delivery in that same transaction; the webhook is called later, outside it.
     */
    @Transactional
    fun processar(movimento: Movimento): ResultadoProcessamento {
        if (processados.existsById(movimento.movimentoId)) {
            return ResultadoProcessamento.Duplicado
        }
        val agora = Instant.now(clock)
        val saida = movimento.quantidadeSaida
        // Read before this movement is saved, so a withdrawal is never compared with itself
        val limiteSaida = saida?.let { limiteDeSaida(movimento.produtoId) }
        processados.save(MovimentoProcessado(movimento.movimentoId, agora, movimento.produtoId, saida))

        val minimo = regras.findByProdutoId(movimento.produtoId)?.quantidadeMinima ?: properties.quantidadeMinimaPadrao
        val niveis =
            buildList {
                AvaliadorEstoque.avaliar(movimento.estoqueAnterior, movimento.estoqueAtual, minimo)?.let(::add)
                if (saida != null && limiteSaida != null && saida > limiteSaida) add(NivelAlerta.SAIDA_ANOMALA)
            }
        if (niveis.isEmpty()) return ResultadoProcessamento.SemAlerta

        return ResultadoProcessamento.Criado(
            niveis.map { nivel ->
                val anomala = nivel == NivelAlerta.SAIDA_ANOMALA
                alertas.save(
                    AlertaEstoque(
                        movimentoId = movimento.movimentoId,
                        produtoId = movimento.produtoId,
                        produtoDescricao = movimento.produtoDescricao,
                        estoqueAtual = movimento.estoqueAtual,
                        quantidadeMinima = minimo,
                        nivel = nivel,
                        criadoEm = agora,
                        quantidadeSaida = saida.takeIf { anomala },
                        limiteSaida = limiteSaida.takeIf { anomala },
                        notificacao = notificacaoInicial(movimento.produtoId, nivel, agora),
                    ),
                )
            },
        )
    }

    private fun limiteDeSaida(produtoId: Long): Int? {
        val regra = properties.anomalia
        val historico = processados.ultimasSaidas(produtoId, Limit.of(regra.janela))
        return AvaliadorSaida.limite(historico, regra.minimoHistorico, regra.fator)
    }

    /** The cooldown holds back the notification only: the alert is stored and listed either way. */
    private fun notificacaoInicial(
        produtoId: Long,
        nivel: NivelAlerta,
        agora: Instant,
    ): Notificacao {
        val webhook = properties.webhook
        if (webhook.url.isBlank()) return Notificacao.DESLIGADA
        val recente =
            alertas.existsByProdutoIdAndNivelAndNotificacaoInAndCriadoEmAfter(
                produtoId,
                nivel,
                NOTIFICADAS,
                agora.minus(webhook.cooldown),
            )
        return if (recente) Notificacao.SUPRIMIDA else Notificacao.PENDENTE
    }

    @Transactional(readOnly = true)
    fun listar(status: StatusAlerta?): List<AlertaEstoque> =
        status?.let(alertas::findAllByStatusOrderByCriadoEmDescIdDesc)
            ?: alertas.findAllByOrderByCriadoEmDescIdDesc()

    @Transactional
    fun reconhecer(id: Long): AlertaEstoque {
        val alerta = alertas.findByIdOrNull(id) ?: throw AlertaNaoEncontradoException(id)
        alerta.reconhecer(Instant.now(clock))
        return alerta
    }

    private companion object {
        val NOTIFICADAS = listOf(Notificacao.PENDENTE, Notificacao.ENVIADA)
    }
}
