package br.com.vortex.alerting.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

enum class NivelAlerta {
    /** The movement took the product to zero or below. */
    ESGOTADO,

    /** The movement took the product below its minimum stock, but not to zero. */
    ABAIXO_DO_MINIMO,
}

enum class StatusAlerta { ABERTO, RECONHECIDO }

/** One alert, raised by the movement [movimentoId] that crossed the threshold. */
@Entity
@Table(name = "alerta_estoque")
class AlertaEstoque(
    @Column(name = "movimento_id", nullable = false, unique = true)
    val movimentoId: Long,
    @Column(name = "produto_id", nullable = false)
    val produtoId: Long,
    @Column(name = "produto_descricao")
    val produtoDescricao: String?,
    @Column(name = "estoque_atual", nullable = false)
    val estoqueAtual: Int,
    @Column(name = "quantidade_minima", nullable = false)
    val quantidadeMinima: Int,
    // VARCHAR on every database: on H2, Hibernate would otherwise expect a native ENUM column and fail validation
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    val nivel: NivelAlerta,
    @Column(name = "criado_em", nullable = false)
    val criadoEm: Instant,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    var status: StatusAlerta = StatusAlerta.ABERTO,
    @Column(name = "reconhecido_em")
    var reconhecidoEm: Instant? = null,
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
) {
    /** Idempotent: acknowledging twice keeps the first timestamp. */
    fun reconhecer(agora: Instant) {
        if (status == StatusAlerta.ABERTO) {
            status = StatusAlerta.RECONHECIDO
            reconhecidoEm = agora
        }
    }
}
