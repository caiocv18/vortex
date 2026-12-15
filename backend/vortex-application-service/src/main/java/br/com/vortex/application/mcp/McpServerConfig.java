package br.com.vortex.application.mcp;

import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * O que as propriedades {@code spring.ai.mcp.server.*} não oferecem: o limite do corpo, a recusa dos métodos sem uso e
 * a da API key fraca. O transporte é o sem sessão (ADR 0016): não há sessão para um usuário ocupar no lugar dos outros.
 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
public class McpServerConfig {

    static final long CORPO_MAXIMO_BYTES = 64L * 1024;
    static final int TAMANHO_MINIMO_DA_API_KEY = 32;

    public McpServerConfig(@Value("${vortex.mcp.api-key}") String apiKey) {
        if (!apiKey.isBlank() && apiKey.length() < TAMANHO_MINIMO_DA_API_KEY) {
            throw new IllegalStateException("VORTEX_MCP_API_KEY tem menos de " + TAMANHO_MINIMO_DA_API_KEY
                    + " caracteres. Gere uma com: openssl rand -hex 32. Sem a variável, /mcp aceita só JWT.");
        }
    }

    /** O nome é o da rota do Spring AI, que assim não registra a dela: a mesma rota, atrás de {@link #limitar}. */
    @Bean
    public RouterFunction<ServerResponse> webMvcStatelessServerRouterFunction(WebMvcStatelessServerTransport transporte) {
        // GET abriria o stream de avisos e DELETE encerraria a sessão: sem nenhum dos dois, a especificação manda 405
        return RouterFunctions.route(
                        RequestPredicates.path("/mcp").and(RequestPredicates.methods(HttpMethod.GET, HttpMethod.DELETE)),
                        requisicao -> ServerResponse.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.POST).build())
                .and(transporte.getRouterFunction().filter(McpServerConfig::limitar));
    }

    /**
     * O transporte lê o corpo inteiro para a memória, sem limite, e o Tomcat não limita JSON: o tamanho tem de vir
     * declarado e ser pequeno.
     */
    private static ServerResponse limitar(ServerRequest requisicao, HandlerFunction<ServerResponse> transporte)
            throws Exception {
        long tamanho = requisicao.headers().contentLength().orElse(-1);
        if (tamanho < 0) {
            return ServerResponse.status(HttpStatus.LENGTH_REQUIRED).build();
        }
        if (tamanho > CORPO_MAXIMO_BYTES) {
            return ServerResponse.status(HttpStatus.CONTENT_TOO_LARGE).build();
        }
        return transporte.handle(requisicao);
    }
}
