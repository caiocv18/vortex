package br.com.vortex.alerting.servico

import br.com.vortex.alerting.config.AlertingProperties
import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.AvaliadorEstoque
import br.com.vortex.alerting.domain.MovimentoProcessado
import br.com.vortex.alerting.domain.MovimentoProcessadoRepository
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import br.com.vortex.alerting.domain.StatusAlerta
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
)

/** What happened to one movement. The `when` over it is checked for exhaustiveness at compile time. */
sealed interface ResultadoProcessamento {
    data class Criado(
        val alerta: AlertaEstoque,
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
     * alert, so a crash between the two leaves neither, and the redelivery tries again.
     */
    @Transactional
    fun processar(movimento: Movimento): ResultadoProcessamento {
        if (processados.existsById(movimento.movimentoId)) {
            return ResultadoProcessamento.Duplicado
        }
        val agora = Instant.now(clock)
        processados.save(MovimentoProcessado(movimento.movimentoId, agora))

        val minimo = regras.findByProdutoId(movimento.produtoId)?.quantidadeMinima ?: properties.quantidadeMinimaPadrao
        val nivel =
            AvaliadorEstoque.avaliar(movimento.estoqueAnterior, movimento.estoqueAtual, minimo)
                ?: return ResultadoProcessamento.SemAlerta

        val alerta =
            alertas.save(
                AlertaEstoque(
                    movimentoId = movimento.movimentoId,
                    produtoId = movimento.produtoId,
                    produtoDescricao = movimento.produtoDescricao,
                    estoqueAtual = movimento.estoqueAtual,
                    quantidadeMinima = minimo,
                    nivel = nivel,
                    criadoEm = agora,
                ),
            )
        return ResultadoProcessamento.Criado(alerta)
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
}
