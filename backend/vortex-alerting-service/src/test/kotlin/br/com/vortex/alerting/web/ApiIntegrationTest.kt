package br.com.vortex.alerting.web

import br.com.vortex.alerting.domain.AlertaEstoque
import br.com.vortex.alerting.domain.AlertaEstoqueRepository
import br.com.vortex.alerting.domain.NivelAlerta
import br.com.vortex.alerting.domain.RegraEstoqueMinimoRepository
import br.com.vortex.alerting.evento.MovimentoEstoqueListener
import br.com.vortex.alerting.evento.MovimentoSqsListener
import br.com.vortex.alerting.notificacao.NotificadorTurnward
import br.com.vortex.alerting.seguranca.TokensDeTeste
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import java.time.Instant
import kotlin.test.assertTrue

/**
 * The REST API against the real H2 schema that Flyway creates; Kafka stays off (the default). Every request goes
 * through the security chain with an ADMIN token ([AutorizacaoIntegrationTest] covers the other roles).
 */
@SpringBootTest
@Import(TokensDeTeste::class)
class ApiIntegrationTest
    @Autowired
    constructor(
        private val context: WebApplicationContext,
        private val alertas: AlertaEstoqueRepository,
        private val regras: RegraEstoqueMinimoRepository,
    ) {
        private lateinit var mvc: MockMvc

        @BeforeEach
        fun setUp() {
            mvc =
                MockMvcBuilders
                    .webAppContextSetup(context)
                    .apply<DefaultMockMvcBuilder>(springSecurity())
                    .defaultRequest<DefaultMockMvcBuilder>(
                        MockMvcRequestBuilders.get("/").header(HttpHeaders.AUTHORIZATION, "Bearer admin"),
                    ).build()
            alertas.deleteAll()
            regras.deleteAll()
        }

        @Test
        fun `sem kafka o listener não existe, sem sqs a fila também não, e sem url o envio ao webhook também não`() {
            assertTrue((context as ApplicationContext).getBeanNamesForType(MovimentoEstoqueListener::class.java).isEmpty())
            assertTrue((context as ApplicationContext).getBeanNamesForType(NotificadorTurnward::class.java).isEmpty())
            assertTrue((context as ApplicationContext).getBeanNamesForType(MovimentoSqsListener::class.java).isEmpty())
        }

        @Test
        fun `ciclo de vida da regra`() {
            mvc.get("/api/regras/7").andExpect { status { isNotFound() } }

            mvc
                .put("/api/regras/7") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"quantidadeMinima":15}"""
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.produtoId") { value(7) }
                    jsonPath("$.quantidadeMinima") { value(15) }
                }

            mvc
                .put("/api/regras/7") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"quantidadeMinima":20}"""
                }.andExpect { jsonPath("$.quantidadeMinima") { value(20) } }

            mvc.get("/api/regras").andExpect {
                status { isOk() }
                jsonPath("$.length()") { value(1) }
                jsonPath("$[0].quantidadeMinima") { value(20) }
            }
            mvc.get("/api/regras/7").andExpect { jsonPath("$.quantidadeMinima") { value(20) } }

            mvc.delete("/api/regras/7").andExpect { status { isNoContent() } }
            mvc.delete("/api/regras/7").andExpect {
                status { isNotFound() }
                jsonPath("$.detail") { value("Regra do produto 7 não encontrada") }
            }
        }

        @Test
        fun `regra inválida responde 400`() {
            for (corpo in listOf("""{"quantidadeMinima":-1}""", """{"quantidadeMinima":1000001}""", "{}")) {
                mvc
                    .put("/api/regras/7") {
                        contentType = MediaType.APPLICATION_JSON
                        content = corpo
                    }.andExpect { status { isBadRequest() } }
            }
        }

        @Test
        fun `lista e reconhece alertas`() {
            val agora = Instant.parse("2026-12-08T10:00:00Z")
            val antigo = alertas.save(AlertaEstoque(1, 7, "Caneta", 3, 10, NivelAlerta.ABAIXO_DO_MINIMO, agora))
            alertas.save(AlertaEstoque(2, 8, null, 0, 10, NivelAlerta.ESGOTADO, agora.plusSeconds(60)))

            mvc.get("/api/alertas").andExpect {
                status { isOk() }
                jsonPath("$.length()") { value(2) }
                jsonPath("$[0].movimentoId") { value(2) }
                jsonPath("$[0].nivel") { value("ESGOTADO") }
                jsonPath("$[0].notificacao") { value("DESLIGADA") }
                jsonPath("$[0].quantidadeSaida") { doesNotExist() }
            }

            mvc.patch("/api/alertas/${antigo.id}/reconhecimento").andExpect {
                status { isOk() }
                jsonPath("$.status") { value("RECONHECIDO") }
            }

            mvc.get("/api/alertas?status=ABERTO").andExpect {
                jsonPath("$.length()") { value(1) }
                jsonPath("$[0].movimentoId") { value(2) }
            }
            mvc.get("/api/alertas?status=RECONHECIDO").andExpect {
                jsonPath("$.length()") { value(1) }
                jsonPath("$[0].reconhecidoEm") { exists() }
            }
            mvc.patch("/api/alertas/999999/reconhecimento").andExpect { status { isNotFound() } }
        }
    }
