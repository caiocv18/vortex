package br.com.vortex.alerting.domain

import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals

class AlertaEstoqueTest {
    private val criado = Instant.parse("2026-12-08T10:00:00Z")

    private fun alerta() =
        AlertaEstoque(
            movimentoId = 1,
            produtoId = 7,
            produtoDescricao = "Caneta",
            estoqueAtual = 3,
            quantidadeMinima = 10,
            nivel = NivelAlerta.ABAIXO_DO_MINIMO,
            criadoEm = criado,
        )

    @Test
    fun `reconhecer marca o alerta e guarda o instante`() {
        val alerta = alerta()
        val agora = criado.plusSeconds(60)

        alerta.reconhecer(agora)

        assertEquals(StatusAlerta.RECONHECIDO, alerta.status)
        assertEquals(agora, alerta.reconhecidoEm)
    }

    @Test
    fun `reconhecer de novo mantém o primeiro instante`() {
        val alerta = alerta()
        val primeiro = criado.plusSeconds(60)

        alerta.reconhecer(primeiro)
        alerta.reconhecer(primeiro.plusSeconds(60))

        assertEquals(primeiro, alerta.reconhecidoEm)
    }
}
