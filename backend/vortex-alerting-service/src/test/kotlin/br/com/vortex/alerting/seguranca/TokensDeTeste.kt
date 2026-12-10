package br.com.vortex.alerting.seguranca

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

/**
 * Stands in for the auth service in the API tests: the token is the name of a user in [USUARIOS], one per
 * role plus one with no role; any other token is invalid.
 */
@TestConfiguration(proxyBeanMethods = false)
class TokensDeTeste {
    @Bean
    @Primary
    fun validadorDeTeste() = ValidadorToken { token -> USUARIOS[token] }

    companion object {
        val PAPEIS = listOf("VIEWER", "USER", "MANAGER", "ADMIN")
        const val SEM_PAPEL = "sem-papel"
        val USUARIOS: Map<String, UsuarioAutenticado> =
            PAPEIS.associate { it.lowercase() to UsuarioAutenticado(it.lowercase(), listOf(it)) } +
                (SEM_PAPEL to UsuarioAutenticado(SEM_PAPEL, emptyList()))
    }
}
