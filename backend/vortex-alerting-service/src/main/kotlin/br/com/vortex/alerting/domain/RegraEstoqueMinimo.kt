package br.com.vortex.alerting.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * Minimum stock of one product. A plain class, not a data class: the generated equals and hashCode would use
 * the id, which only exists after persist, and break identity in sets and in the persistence context.
 */
@Entity
@Table(name = "regra_estoque_minimo")
class RegraEstoqueMinimo(
    @Column(name = "produto_id", nullable = false, unique = true)
    val produtoId: Long,
    @Column(name = "quantidade_minima", nullable = false)
    var quantidadeMinima: Int,
    @Column(name = "atualizada_em", nullable = false)
    var atualizadaEm: Instant,
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
)
