package br.com.vortex.alerting.servico

import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

class RegraNaoEncontradaException(
    produtoId: Long,
) : RuntimeException("Regra do produto $produtoId não encontrada")

@Service
class RegraService(
    private val regras: RegraEstoqueMinimoRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun listar(): List<RegraEstoqueMinimo> = regras.findAllByOrderByProdutoIdAsc()

    @Transactional(readOnly = true)
    fun buscar(produtoId: Long): RegraEstoqueMinimo = regras.findByProdutoId(produtoId) ?: throw RegraNaoEncontradaException(produtoId)

    /** Creates the rule of the product or replaces its minimum: PUT semantics, keyed by the product. */
    @Transactional
    fun definir(
        produtoId: Long,
        quantidadeMinima: Int,
    ): RegraEstoqueMinimo {
        val agora = Instant.now(clock)
        val regra =
            regras.findByProdutoId(produtoId)?.apply {
                this.quantidadeMinima = quantidadeMinima
                atualizadaEm = agora
            } ?: RegraEstoqueMinimo(produtoId, quantidadeMinima, agora)
        return regras.save(regra)
    }

    @Transactional
    fun remover(produtoId: Long) {
        regras.delete(buscar(produtoId))
    }
}
