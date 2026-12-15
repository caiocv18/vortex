package br.com.vortex.application.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

/**
 * O {@code /mcp} por HTTP puro, para os testes que olham o status. O {@code initialize} é válido e leva os dois
 * Accept: sem eles o transporte responde 400 antes de tudo, e o teste não distinguiria aberto de fechado.
 */
public final class McpHttp {

    private static final String INITIALIZE = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",\
            "capabilities":{},"clientInfo":{"name":"teste","version":"1"}}}""";

    private McpHttp() {
    }

    static BodyPublisher corpoDoInitialize() {
        return BodyPublishers.ofString(INITIALIZE);
    }

    /** Status de um {@code initialize}; token nulo manda a requisição sem credencial. */
    public static int initialize(int porta, String caminho, String token) {
        return enviar(porta, caminho, token, "POST", corpoDoInitialize()).statusCode();
    }

    /** Status de um {@code initialize} com a API key e, se houver, também o token. */
    static int initializeComApiKey(int porta, String caminho, String token, String apiKey) {
        return enviar(porta, caminho, token, apiKey, "POST", corpoDoInitialize()).statusCode();
    }

    static HttpResponse<Void> enviar(int porta, String caminho, String token, String metodo, BodyPublisher corpo) {
        return enviar(porta, caminho, token, null, metodo, corpo);
    }

    static HttpResponse<Void> enviar(int porta, String caminho, String token, String apiKey, String metodo,
                                     BodyPublisher corpo) {
        HttpRequest.Builder requisicao = HttpRequest.newBuilder(URI.create("http://localhost:" + porta + caminho))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(metodo, corpo);
        if (token != null) {
            requisicao.header("Authorization", "Bearer " + token);
        }
        if (apiKey != null) {
            requisicao.header("X-API-Key", apiKey);
        }
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(requisicao.build(), BodyHandlers.discarding());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
