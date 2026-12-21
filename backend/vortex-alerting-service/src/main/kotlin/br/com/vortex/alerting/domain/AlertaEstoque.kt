package br.com.vortex.alerting.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.DynamicUpdate
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

enum class NivelAlerta {
    /** The movement took the product to zero or below. */
    ESGOTADO,

    /** The movement took the product below its minimum stock, but not to zero. */
    ABAIXO_DO_MINIMO,

    /** The withdrawal was far larger than the product's latest ones ([AvaliadorSaida]). */
    SAIDA_ANOMALA,
}

enum class StatusAlerta { ABERTO, RECONHECIDO }

/** Where the delivery of an alert to the webhook stands. The row itself is the queue (ADR 0017). */
enum class Notificacao {
    /** Waiting for the next delivery round. */
    PENDENTE,

    /** The webhook accepted it. */
    ENVIADA,

    /** Not sent: the same product and level was notified less than the cooldown ago. */
    SUPRIMIDA,

    /** The webhook answered 400: sending the same body again cannot work. */
    RECUSADA,

    /** Raised while no webhook was configured. */
    DESLIGADA,
}

/**
 * One alert, raised by the movement [movimentoId]. Only the changed columns are updated, so acknowledging an
 * alert and marking its delivery at the same time do not undo each other.
 */
@Entity
@DynamicUpdate
@Table(name = "alerta_estoque")
class AlertaEstoque(
    @Column(name = "movimento_id", nullable = false)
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
    /** Units withdrawn and the usual limit they passed; only on [NivelAlerta.SAIDA_ANOMALA]. */
    @Column(name = "quantidade_saida")
    val quantidadeSaida: Int? = null,
    @Column(name = "limite_saida")
    val limiteSaida: Int? = null,
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    val notificacao: Notificacao = Notificacao.DESLIGADA,
    @Column(name = "notificado_em")
    val notificadoEm: Instant? = null,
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
