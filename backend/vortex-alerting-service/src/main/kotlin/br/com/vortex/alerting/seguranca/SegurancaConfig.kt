package br.com.vortex.alerting.seguranca

import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ResourceLoader
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Every path under `/api` takes the auth service's access token (`Authorization: Bearer`), and each handler checks the roles
 * with [PodeLer] or [PodeEscrever]. `/actuator/health` is public; every other path is denied.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
class SegurancaConfig {
    @Bean
    fun verificadorTokenLocal(
        resourceLoader: ResourceLoader,
        @Value("\${auth.jwt.public-key-location:}") local: String,
        @Value("\${auth.jwt.issuer:${VerificadorTokenLocal.EMISSOR_PADRAO}}") emissor: String,
    ) = VerificadorTokenLocal(VerificadorTokenLocal.carregarChavePublica(resourceLoader, local), emissor)

    @Bean
    fun cadeiaDeSeguranca(
        http: HttpSecurity,
        validador: ValidadorToken,
    ): SecurityFilterChain =
        http
            // No CSRF: the API is stateless, the token travels in the Authorization header, which a browser never
            // attaches by itself, and there is no session cookie
            .csrf { it.disable() } // NOSONAR kotlin:S4502, see the comment above
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            // Without a token (or with one the auth service rejects) the answer is 401, not the default 403
            .exceptionHandling { it.authenticationEntryPoint(HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)) }
            .authorizeHttpRequests {
                it
                    // The error dispatch of a 403 or a 404 carries no token and would otherwise end as 401
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers("/actuator/health")
                    .permitAll()
                    .requestMatchers("/api/**")
                    .authenticated()
                    .anyRequest()
                    .denyAll()
            }.addFilterBefore(FiltroJwt(validador), UsernamePasswordAuthenticationFilter::class.java)
            .build()
}

/**
 * Authenticates the request whose bearer token the [ValidadorToken] accepts, with one `ROLE_<name>` authority
 * per role. Not a bean, so Boot never registers it as a servlet filter of its own outside the security chain.
 */
class FiltroJwt(
    private val validador: ValidadorToken,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val cabecalho = request.getHeader(HttpHeaders.AUTHORIZATION)
        if (cabecalho != null && cabecalho.startsWith(PREFIXO)) {
            validador.validar(cabecalho.substring(PREFIXO.length))?.let { usuario ->
                val autenticacao =
                    UsernamePasswordAuthenticationToken.authenticated(
                        usuario.nome,
                        null,
                        usuario.papeis.map { SimpleGrantedAuthority("ROLE_$it") },
                    )
                autenticacao.details = WebAuthenticationDetailsSource().buildDetails(request)
                SecurityContextHolder.getContext().authentication = autenticacao
            }
        }
        filterChain.doFilter(request, response)
    }

    private companion object {
        const val PREFIXO = "Bearer "
    }
}
