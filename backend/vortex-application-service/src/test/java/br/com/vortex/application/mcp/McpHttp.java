package br.com.vortex.application.mcp;

import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;

/**
 * Um {@code initialize} válido por HTTP puro, para os testes que olham o status. Sem os dois Accept o transporte
 * responde 400 antes de tudo, e o teste não distinguiria aberto de fechado.
 */
public final class McpHttp {

    private static final String INITIALIZE = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",\
            "capabilities":{},"clientInfo":{"name":"teste","version":"1"}}}""";

    private McpHttp() {
    }

    public static ResponseEntity<String> initialize(TestRestTemplate rest, String caminho, String token) {
        return rest.exchange(caminho, HttpMethod.POST, new HttpEntity<>(INITIALIZE, cabecalhos(token)), String.class);
    }

    static HttpHeaders cabecalhos(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM));
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return headers;
    }
}
