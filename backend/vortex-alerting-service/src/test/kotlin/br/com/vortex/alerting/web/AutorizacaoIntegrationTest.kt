package br.com.vortex.alerting.web

import br.com.vortex.alerting.seguranca.TokensDeTeste
import br.com.vortex.alerting.seguranca.TokensDeTeste.Companion.PAPEIS
import br.com.vortex.alerting.seguranca.TokensDeTeste.Companion.SEM_PAPEL
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * The role matrix of docs/security/roles.md (alerting section) over the real security chain: every route, every
 * role, plus the requests without a token or with one the auth service rejects.
 */
@SpringBootTest
@Import(TokensDeTeste::class)
class AutorizacaoIntegrationTest
    @Autowired
    constructor(
        private val context: WebApplicationContext,
    ) {
        private lateinit var mvc: MockMvc

        @BeforeEach
        fun setUp() {
            mvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).build()
        }

        private fun status(
            rota: Rota,
            token: String?,
            cabecalho: String? = token?.let { "Bearer $it" },
        ): Int {
            val requisicao = request(rota.metodo, rota.caminho.replace("{produtoId}", "7").replace("{id}", "999999"))
            if (rota.metodo == HttpMethod.PUT) {
                requisicao.contentType(MediaType.APPLICATION_JSON).content("""{"quantidadeMinima":5}""")
            }
            cabecalho?.let { requisicao.header(HttpHeaders.AUTHORIZATION, it) }
            return mvc
                .perform(requisicao)
                .andReturn()
                .response.status
        }

        @Test
        fun `cada papel passa ou é recusado conforme a matriz`() {
            for ((rota, permitidos) in MATRIZ) {
                for (papel in PAPEIS) {
                    val resultado = status(rota, papel.lowercase())
                    if (papel in permitidos) {
                        assertNotEquals(401, resultado, "$papel em $rota")
                        assertNotEquals(403, resultado, "$papel em $rota")
                    } else {
                        assertEquals(403, resultado, "$papel em $rota")
                    }
                }
                assertEquals(403, status(rota, SEM_PAPEL), "usuário sem papel em $rota")
            }
        }

        @Test
        fun `sem token, com token recusado ou sem Bearer a API responde 401`() {
            for (rota in MATRIZ.keys) {
                assertEquals(401, status(rota, null), "sem token em $rota")
                assertEquals(401, status(rota, "recusado"), "token recusado em $rota")
                assertEquals(401, status(rota, null, "Basic YWRtaW46YWRtaW4="), "Basic em $rota")
            }
        }

        @Test
        fun `health é público e o resto fora da API é negado`() {
            assertEquals(200, status(Rota(HttpMethod.GET, "/actuator/health"), null))
            assertEquals(401, status(Rota(HttpMethod.GET, "/qualquer"), null))
            assertEquals(403, status(Rota(HttpMethod.GET, "/qualquer"), "admin"))
        }

        @Test
        fun `toda rota da API tem PreAuthorize e uma linha na matriz`() {
            val mapeamento = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping::class.java)
            val rotas =
                mapeamento.handlerMethods
                    .filter { (info, _) -> info.pathPatternsCondition!!.patternValues.any { it.startsWith("/api/") } }
                    .flatMap { (info, handler) ->
                        assertNotNull(
                            AnnotatedElementUtils.findMergedAnnotation(handler.method, PreAuthorize::class.java)
                                ?: AnnotatedElementUtils.findMergedAnnotation(handler.beanType, PreAuthorize::class.java),
                            "sem @PreAuthorize: $info",
                        )
                        info.methodsCondition.methods.flatMap { metodo ->
                            info.pathPatternsCondition!!.patternValues.map { Rota(HttpMethod.valueOf(metodo.name), it) }
                        }
                    }
            assertEquals(MATRIZ.keys, rotas.toSet())
        }

        data class Rota(
            val metodo: HttpMethod,
            val caminho: String,
        ) {
            override fun toString() = "$metodo $caminho"
        }

        private companion object {
            val LEITURA = PAPEIS.toSet()
            val ESCRITA = setOf("USER", "MANAGER", "ADMIN")

            /** Same rows as docs/security/roles.md, alerting service section. */
            val MATRIZ =
                mapOf(
                    Rota(HttpMethod.GET, "/api/regras") to LEITURA,
                    Rota(HttpMethod.GET, "/api/regras/{produtoId}") to LEITURA,
                    Rota(HttpMethod.PUT, "/api/regras/{produtoId}") to ESCRITA,
                    Rota(HttpMethod.DELETE, "/api/regras/{produtoId}") to ESCRITA,
                    Rota(HttpMethod.GET, "/api/alertas") to LEITURA,
                    Rota(HttpMethod.PATCH, "/api/alertas/{id}/reconhecimento") to ESCRITA,
                )
        }
    }
