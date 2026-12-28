package br.com.vortex.alerting.seguranca

import org.slf4j.LoggerFactory
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.ResourceLoader
import org.springframework.security.converter.RsaKeyConverters
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.io.IOException
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.util.HexFormat

/**
 * Local, offline check of the auth service's access tokens, used only while the auth service does not answer
 * (the app's `AuthTokenVerifier`). The auth service (smallrye-jwt) signs with RS256, so this checks the
 * signature with its PUBLIC key, the issuer, and an expiration that is present and in the future; it accepts
 * only access tokens (a refresh token has no `email`, and carries `type: refresh`) and refuses `active: false`.
 *
 * Fails closed: with no key, an unreadable one, or the one exposed in the git history
 * (`docs/security/exposed-keys.md`), every token is invalid. What it cannot see is the server's state (a user
 * deactivated or a role changed after the token was issued), so it only stands in while the auth service is
 * down, for at most the access token's lifetime (15 minutes).
 *
 * @param chavePublica the auth service's RSA public key; `null` refuses every token
 * @param emissor issuer required in `iss`; blank means [EMISSOR_PADRAO]
 */
class VerificadorTokenLocal(
    chavePublica: RSAPublicKey?,
    emissor: String,
) {
    private val decoder: JwtDecoder? =
        chavePublica?.let { chave ->
            // withPublicKey accepts RS256 only: HS256, alg=none and another RSA key fail as JwtException
            NimbusJwtDecoder.withPublicKey(chave).build().apply {
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        JwtTimestampValidator(TOLERANCIA_RELOGIO),
                        JwtIssuerValidator(emissor.trim().ifEmpty { EMISSOR_PADRAO }),
                    ),
                )
            }
        }

    init {
        if (chavePublica == null) {
            log.warn(
                "Auth public key not configured (auth.jwt.public-key-location / AUTH_JWT_PUBLIC_KEY_LOCATION): " +
                    "while the auth service is unavailable every token will be rejected",
            )
        }
    }

    /** The token's user when it passes every check above; `null` otherwise. */
    fun verificar(token: String): UsuarioAutenticado? {
        val decoder = decoder ?: return null
        val jwt =
            try {
                decoder.decode(token)
            } catch (e: JwtException) {
                log.debug("Local token validation rejected the token: {}", e.message)
                return null
            }
        val email = jwt.claims["email"] as? String
        val valido =
            jwt.expiresAt != null &&
                !jwt.subject.isNullOrBlank() &&
                email != null &&
                jwt.claims["type"] != "refresh" &&
                jwt.claims["active"] != false
        if (!valido) return null
        val papeis = (jwt.claims["roles"] as? Collection<*>).orEmpty().filterNotNull().map { it.toString() }
        return UsuarioAutenticado(jwt.claims["username"] as? String ?: email!!, papeis)
    }

    companion object {
        /** Default issuer of the auth service (its `auth.jwt.issuer`, `JWT_ISSUER`). */
        const val EMISSOR_PADRAO = "vortex-auth-service"

        /** SHA-256 of the DER SubjectPublicKeyInfo, which is what `RSAPublicKey.getEncoded()` returns. */
        private const val SHA256_CHAVE_EXPOSTA = "fc40826a697a7b5cb79afb6531da127d5aea60858932a621c166b0d6ddbed364"

        private val TOLERANCIA_RELOGIO: Duration = Duration.ofSeconds(30)
        private val log = LoggerFactory.getLogger(VerificadorTokenLocal::class.java)

        /**
         * Reads the auth service's `publicKey.pem` (X.509 `BEGIN PUBLIC KEY`) from a file path, or a
         * `classpath:` or `file:` location. Blank means no key; an unreadable key, or the exposed one, is logged
         * and also means no key, so the service still starts and the fallback refuses every token.
         */
        fun carregarChavePublica(
            resourceLoader: ResourceLoader,
            local: String,
        ): RSAPublicKey? {
            val caminho = local.trim()
            if (caminho.isEmpty()) return null
            val recurso =
                if (caminho.startsWith(ResourceLoader.CLASSPATH_URL_PREFIX) || caminho.startsWith("file:")) {
                    resourceLoader.getResource(caminho)
                } else {
                    FileSystemResource(caminho)
                }
            return try {
                recurso.inputStream.use { RsaKeyConverters.x509().convert(it) }.also {
                    recusarChaveExposta(it)
                    log.info("Auth public key loaded from {} for local token validation", caminho)
                }
            } catch (e: IOException) {
                log.error("Could not read the auth public key from {}: {}. Local token validation is disabled", caminho, e.message)
                null
            } catch (e: IllegalArgumentException) {
                log.error("Could not use the auth public key from {}: {}. Local token validation is disabled", caminho, e.message)
                null
            }
        }

        /** The private half of that pair is public: with this key, anyone could sign a token with any role. */
        private fun recusarChaveExposta(chave: RSAPublicKey) {
            val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chave.encoded))
            require(sha256 != SHA256_CHAVE_EXPOSTA) {
                "it belongs to the pair exposed in the git history, see docs/security/exposed-keys.md"
            }
        }
    }
}
