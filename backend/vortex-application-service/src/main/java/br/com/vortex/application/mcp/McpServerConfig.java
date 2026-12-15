package br.com.vortex.application.mcp;

import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.time.Duration;

/**
 * Os limites do transporte MCP que as propriedades {@code spring.ai.mcp.server.*} não oferecem. Importam porque abrir
 * sessão só pede um token válido, sem papel nenhum, e a JVM roda com 320 MB de heap.
 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
public class McpServerConfig {

    static final Duration SESSAO_OCIOSA = Duration.ofMinutes(30);
    static final int MAXIMO_DE_SESSOES = 100;
    static final long CORPO_MAXIMO_BYTES = 64L * 1024;

    /**
     * As sessões ficam num mapa em memória, com o que o cliente mandou no {@code initialize}. Por padrão cabem 100 mil,
     * e só saem com o DELETE do cliente: quem cai sem mandá-lo deixaria a sessão até a JVM sair.
     */
    @Bean
    public McpServerCustomizer<WebMvcStreamableServerTransportProvider.Builder> limitesDeSessao() {
        return transporte -> transporte.sessionIdleTimeout(SESSAO_OCIOSA).maxSessions(MAXIMO_DE_SESSOES);
    }

    /** O nome é o da rota do Spring AI, que assim não registra a dela: a mesma rota, atrás de {@link #limitar}. */
    @Bean
    public RouterFunction<ServerResponse> webMvcStreamableServerRouterFunction(
            WebMvcStreamableServerTransportProvider transporte) {
        return transporte.getRouterFunction().filter(McpServerConfig::limitar);
    }

    /**
     * O GET abriria um stream de escuta sem prazo, para avisos que este servidor não manda: ele segura a conexão de um
     * cliente que já caiu e faz o desligamento da aplicação esperar 30 s. A especificação permite recusá-lo com 405.
     *
     * <p>O transporte lê o corpo inteiro para a memória, sem limite, e o Tomcat não limita JSON: o tamanho tem de vir
     * declarado e ser pequeno.
     */
    private static ServerResponse limitar(ServerRequest requisicao, HandlerFunction<ServerResponse> transporte)
            throws Exception {
        if (requisicao.method().equals(HttpMethod.GET)) {
            return ServerResponse.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.POST, HttpMethod.DELETE).build();
        }
        if (requisicao.method().equals(HttpMethod.POST)) {
            long tamanho = requisicao.headers().contentLength().orElse(-1);
            if (tamanho < 0) {
                return ServerResponse.status(HttpStatus.LENGTH_REQUIRED).build();
            }
            if (tamanho > CORPO_MAXIMO_BYTES) {
                return ServerResponse.status(HttpStatus.CONTENT_TOO_LARGE).build();
            }
        }
        return transporte.handle(requisicao);
    }
}
