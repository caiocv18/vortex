package br.com.vortex.application.config.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * A API key do {@code /mcp} (ADR 0016), para o agente que não renova um JWT de 15 minutos. Só vale ali e entra com o
 * papel USER: escreve, e não vê o que é de ADMIN.
 *
 * <p>Sem o header a requisição segue para o {@link JwtAuthenticationFilter}. Com o header, a chave decide: errada, ou
 * sem chave configurada, é 401 mesmo que venha um JWT válido junto.
 */
public class McpApiKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";
    /** Vai no {@code userId} dos eventos do movimento. Os dois-pontos o serviço de autorização recusa num cadastro. */
    public static final String USUARIO = "mcp:agente";

    private static final RequestMatcher MCP = PathPatternRequestMatcher.withDefaults().matcher("/mcp/**");

    private final boolean ligada;
    private final byte[] chave;
    private final AuthenticationEntryPoint recusa;

    public McpApiKeyFilter(String chave, AuthenticationEntryPoint recusa) {
        this.ligada = !chave.isBlank();
        this.chave = chave.getBytes(StandardCharsets.UTF_8);
        this.recusa = recusa;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !MCP.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String recebida = request.getHeader(HEADER);
        if (recebida != null) {
            // O tempo do isEqual só depende do tamanho do primeiro argumento: o da chave recebida, que quem chama já sabe
            if (!ligada || !MessageDigest.isEqual(recebida.getBytes(StandardCharsets.UTF_8), chave)) {
                recusa.commence(request, response, new BadCredentialsException("API key recusada"));
                return;
            }
            SecurityContext contexto = SecurityContextHolder.createEmptyContext();
            contexto.setAuthentication(new UsernamePasswordAuthenticationToken(USUARIO, null,
                    AuthorityUtils.createAuthorityList("ROLE_USER")));
            SecurityContextHolder.setContext(contexto);
        }
        filterChain.doFilter(request, response);
    }
}
