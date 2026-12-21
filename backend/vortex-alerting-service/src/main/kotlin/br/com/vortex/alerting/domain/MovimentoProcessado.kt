package br.com.vortex.alerting.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * Every movement already handled, alert or not. The primary key makes a redelivered event (Kafka is at least
 * once) a no-op instead of a second alert.
 */
@Entity
@Table(name = "movimento_processado")
class MovimentoProcessado(
    @Id
    @Column(name = "movimento_id")
    val movimentoId: Long,
    @Column(name = "processado_em", nullable = false)
    val processadoEm: Instant,
    @Column(name = "produto_id")
    val produtoId: Long? = null,
    /** Units withdrawn, or `null` on an inbound movement: the history [AvaliadorSaida] reads. */
    @Column(name = "quantidade_saida")
    val quantidadeSaida: Int? = null,
)
