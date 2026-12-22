package br.com.vortex.alerting.domain

import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

interface RegraEstoqueMinimoRepository : JpaRepository<RegraEstoqueMinimo, Long> {
    fun findByProdutoId(produtoId: Long): RegraEstoqueMinimo?

    fun findAllByOrderByProdutoIdAsc(): List<RegraEstoqueMinimo>
}

interface AlertaEstoqueRepository : JpaRepository<AlertaEstoque, Long> {
    fun findAllByOrderByCriadoEmDescIdDesc(): List<AlertaEstoque>

    fun findAllByStatusOrderByCriadoEmDescIdDesc(status: StatusAlerta): List<AlertaEstoque>

    fun findAllByNotificacaoOrderByIdAsc(
        notificacao: Notificacao,
        limite: Limit,
    ): List<AlertaEstoque>

    fun existsByProdutoIdAndNivelAndNotificacaoInAndCriadoEmAfter(
        produtoId: Long,
        nivel: NivelAlerta,
        notificacoes: Collection<Notificacao>,
        depoisDe: Instant,
    ): Boolean

    /** Touches the delivery columns only: the alert may be acknowledged while the webhook answers. */
    @Transactional
    @Modifying
    @Query("update AlertaEstoque a set a.notificacao = :notificacao, a.notificadoEm = :em where a.id = :id")
    fun marcarNotificacao(
        id: Long,
        notificacao: Notificacao,
        em: Instant,
    )
}

interface MovimentoProcessadoRepository : JpaRepository<MovimentoProcessado, Long> {
    /** The latest withdrawals of the product, newest first. */
    @Query(
        "select m.quantidadeSaida from MovimentoProcessado m " +
            "where m.produtoId = :produtoId and m.quantidadeSaida is not null order by m.movimentoId desc",
    )
    fun ultimasSaidas(
        produtoId: Long,
        limite: Limit,
    ): List<Int>
}
