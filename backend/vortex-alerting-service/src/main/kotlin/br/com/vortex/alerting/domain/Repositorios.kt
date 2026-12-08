package br.com.vortex.alerting.domain

import org.springframework.data.jpa.repository.JpaRepository

interface RegraEstoqueMinimoRepository : JpaRepository<RegraEstoqueMinimo, Long> {
    fun findByProdutoId(produtoId: Long): RegraEstoqueMinimo?

    fun findAllByOrderByProdutoIdAsc(): List<RegraEstoqueMinimo>
}

interface AlertaEstoqueRepository : JpaRepository<AlertaEstoque, Long> {
    fun findAllByOrderByCriadoEmDescIdDesc(): List<AlertaEstoque>

    fun findAllByStatusOrderByCriadoEmDescIdDesc(status: StatusAlerta): List<AlertaEstoque>
}

interface MovimentoProcessadoRepository : JpaRepository<MovimentoProcessado, Long>
