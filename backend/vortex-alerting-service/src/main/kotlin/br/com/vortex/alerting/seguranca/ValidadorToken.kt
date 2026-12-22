package br.com.vortex.alerting.seguranca

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.time.Duration

/** The user behind a valid access token: the principal's name and the roles the auth service granted. */
data class UsuarioAutenticado(
    val nome: String,
    val papeis: List<String>,
)

/** Turns a bearer token into its user, or `null` when the token is not valid. */
fun interface ValidadorToken {
    fun validar(token: String): UsuarioAutenticado?
}

/**
 * The app's flow (`AuthServiceClient` and `AuthTokenVerifier`): `POST /api/auth/validate-token` on the auth
 * service, which reads the user from its database, so a deactivated user or a role change applies on the next
 * request. A logout does not: it only revokes the refresh token, and an access token already issued keeps
 * working until it expires (ADR 0013). When that call fails (connection, timeout, 4xx or 5xx, unreadable body),
 * the token is checked locally with the auth service's RS256 public key ([VerificadorTokenLocal]); a
 * `valid: false` answer is final and never falls back.
 *
 * Unlike the app there is no circuit breaker or retry: a refused connection fails at once, and a hung auth
 * service costs at most the timeouts below per request.
 */
@Component
class ValidadorTokenAuth(
    restClientBuilder: RestClient.Builder,
    private val verificadorLocal: VerificadorTokenLocal,
    @Value("\${auth.service.url:http://localhost:8081}") urlAuth: String,
) : ValidadorToken {
    private val restClient =
        restClientBuilder
            .baseUrl(urlAuth)
            .requestFactory(
                SimpleClientHttpRequestFactory().apply {
                    setConnectTimeout(TIMEOUT)
                    setReadTimeout(TIMEOUT)
                },
            ).build()

    override fun validar(token: String): UsuarioAutenticado? {
        val resposta: RespostaValidacao? =
            try {
                restClient
                    .post()
                    .uri("/api/auth/validate-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(mapOf("token" to token))
                    .retrieve()
                    .body(RespostaValidacao::class.java)
            } catch (e: RestClientException) {
                log.warn("Auth service unavailable, validating the token locally with the auth public key: {}", e.message)
                return verificadorLocal.verificar(token)
            }
        // A 200 with no body arrives as null; paraUsuario takes a nullable receiver, because SonarCloud reads the
        // RestClient result as non-null and flags a ?. here (kotlin:S6619) while the empty body does happen
        return resposta.paraUsuario()
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(3)
        val log = LoggerFactory.getLogger(ValidadorTokenAuth::class.java)
    }
}

/**
 * Body of the auth service's `validate-token` (`ValidateTokenResponse`). Without `roles` the user is
 * authenticated with no authority, so every endpoint answers 403 (fail closed, as in the app).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class RespostaValidacao(
    val valid: Boolean = false,
    val username: String? = null,
    val email: String? = null,
    val roles: List<String>? = null,
)

/**
 * The user of a validate-token answer: the username, or the e-mail when the username is missing, as the app's
 * filter does. No answer (an empty body), `valid: false` or neither name means no user.
 */
fun RespostaValidacao?.paraUsuario(): UsuarioAutenticado? {
    if (this == null || !valid) return null
    val nome = username ?: email ?: return null
    return UsuarioAutenticado(nome, roles.orEmpty())
}
