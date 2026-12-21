package br.com.vortex.alerting.notificacao

import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.Notificacao
import br.com.vortex.alerting.domain.StatusAlerta
import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.Movimento
import br.com.vortex.alerting.servico.ResultadoProcessamento
import com.sun.net.httpserver.HttpServer
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The whole delivery on the real H2 schema: a withdrawal far above the product's history is stored as two alerts,
 * the scheduler sends each once, a second unusual withdrawal inside the cooldown is stored but not sent, and an
 * acknowledgement made before the delivery survives it.
 */
@SpringBootTest(properties = ["alerting.webhook.intervalo=200ms"])
class NotificacaoIntegrationTest
    @Autowired
    constructor(
        private val alertaService: AlertaService,
        private val alertas: AlertaEstoqueRepository,
    ) {
        @Test
        fun `saída anômala chega uma vez ao webhook e a seguinte fica no cooldown`() {
            // 0..9 are the product's usual withdrawals of 5; produto 900 is used by no other test
            (0L..9L).forEach { alertaService.processar(Movimento(9000 + it, 900, "Toner", 1000, 995, quantidadeSaida = 5)) }
            val resultado = alertaService.processar(Movimento(9100, 900, "Toner", 995, 0, quantidadeSaida = 995))
            val criados = assertIs<ResultadoProcessamento.Criado>(resultado).alertas
            assertEquals(listOf(NivelAlerta.ESGOTADO, NivelAlerta.SAIDA_ANOMALA), criados.map { it.nivel })
            alertaService.reconhecer(criados.first().id!!)

            await atMost Duration.ofSeconds(10) untilAsserted { assertEquals(2, recebidos.size) }
            val doProduto = alertas.findAll().filter { it.produtoId == 900L }.associateBy { it.nivel }
            assertTrue(doProduto.values.all { it.notificacao == Notificacao.ENVIADA && it.notificadoEm != null })
            assertEquals(StatusAlerta.RECONHECIDO, doProduto.getValue(NivelAlerta.ESGOTADO).status)
            assertTrue(recebidos.any { it.contains(""""startsAt":"${doProduto.getValue(NivelAlerta.SAIDA_ANOMALA).criadoEm}"""") })

            // The first unusual withdrawal is history now and lifts the limit to about 949
            val outra = alertaService.processar(Movimento(9101, 900, "Toner", 10000, 5000, quantidadeSaida = 5000))
            assertEquals(Notificacao.SUPRIMIDA, assertIs<ResultadoProcessamento.Criado>(outra).alertas.single().notificacao)
            Thread.sleep(1000)
            assertEquals(2, recebidos.size)
        }

        companion object {
            private val recebidos = CopyOnWriteArrayList<String>()
            private val turnward =
                HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                    createContext("/webhooks/alertmanager") { troca ->
                        recebidos += troca.requestBody.readAllBytes().decodeToString()
                        troca.sendResponseHeaders(202, -1)
                        troca.close()
                    }
                    start()
                }

            @JvmStatic
            @DynamicPropertySource
            fun webhook(registry: DynamicPropertyRegistry) {
                registry.add("alerting.webhook.url") { "http://127.0.0.1:${turnward.address.port}/webhooks/alertmanager" }
            }

            @JvmStatic
            @AfterAll
            fun parar() {
                turnward.stop(0)
            }
        }
    }
