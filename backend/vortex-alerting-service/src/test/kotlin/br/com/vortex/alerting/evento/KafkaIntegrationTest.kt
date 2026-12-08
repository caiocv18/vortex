package br.com.vortex.alerting.evento

import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.MovimentoProcessadoRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.RegraEstoqueMinimo
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import org.apache.kafka.clients.producer.ProducerRecord
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.test.context.EmbeddedKafka
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole path on a real (embedded, KRaft) broker: the JSON the app writes, with the __TypeId__ header of
 * the app's own Java class, goes through the listener into the database.
 */
@SpringBootTest(
    properties = [
        "alerting.kafka.enabled=true",
        "spring.kafka.bootstrap-servers=\${spring.embedded.kafka.brokers}",
    ],
)
@EmbeddedKafka(partitions = 1, topics = ["vortex.movimento.estoque"])
class KafkaIntegrationTest
    @Autowired
    constructor(
        private val kafka: KafkaTemplate<String, String>,
        private val alertas: AlertaEstoqueRepository,
        private val regras: RegraEstoqueMinimoRepository,
        private val processados: MovimentoProcessadoRepository,
    ) {
        private fun evento(
            movimentoId: Long,
            anterior: Int,
            atual: Int,
        ) = """
            {"eventId":"e-$movimentoId","timestamp":"2026-12-08T07:00:00","eventType":"MOVIMENTO_ESTOQUE",
             "version":"1.0","movimentoId":$movimentoId,"produtoId":77,"produtoDescricao":"Grampeador",
             "tipoMovimentacao":"SAIDA","quantidadeMovimentada":1,"estoqueAnterior":$anterior,
             "estoqueAtual":$atual,"tipoProduto":"Papelaria"}
            """.trimIndent()

        private fun publicar(payload: String) {
            val record = ProducerRecord("vortex.movimento.estoque", "produto-77", payload)
            record.headers().add("__TypeId__", "br.com.vortex.application.dto.MovimentoEstoqueEventDTO".toByteArray())
            kafka.send(record).get()
        }

        @Test
        fun `movimento que cruza a regra vira um alerta só, mesmo reentregue e depois de um payload inválido`() {
            regras.save(RegraEstoqueMinimo(77, 5, Instant.now()))

            publicar("lixo que não é json")
            publicar(evento(1001, 6, 4))
            publicar(evento(1001, 6, 4))
            publicar(evento(1002, 4, 3))

            // One partition keeps the order: once 1002 is in, everything published before it was consumed
            await atMost Duration.ofSeconds(30) untilAsserted {
                assertTrue(processados.existsById(1002))
            }
            assertTrue(processados.existsById(1001))
            val doProduto = alertas.findAll().filter { it.produtoId == 77L }
            assertEquals(1, doProduto.size)
            assertEquals(NivelAlerta.ABAIXO_DO_MINIMO, doProduto.single().nivel)
            assertEquals(5, doProduto.single().quantidadeMinima)
            assertEquals(1001, doProduto.single().movimentoId)
        }
    }
