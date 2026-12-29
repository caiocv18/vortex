package br.com.vortex.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PrevisaoSemanalCenarios} no H2, o banco do {@code dev} e do modo leve, mais as recusas de entrada, que não
 * chegam ao banco e por isso não se repetem no PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class PrevisaoSemanalH2IntegrationTest extends PrevisaoSemanalCenarios {

    private static final int CORPO_MAXIMO = 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> CAMPOS = List.of("produtoId", "semana", "quantidadePrevista", "limiteInferior",
            "limiteSuperior", "modelo", "geradoEm");

    @LocalServerPort
    private int porta;

    @ParameterizedTest
    @FieldSource("CAMPOS")
    void todoCampoEhObrigatorio(String campo) {
        Map<String, Object> previsao = previsaoValida();
        previsao.remove(campo);

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0]." + campo);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 6})
    void semanaQueNaoComecaNaSegundaFeiraEhRecusada(int diasDepois) {
        Map<String, Object> previsao = previsaoValida();
        previsao.computeIfPresent("semana", (campo, semana) ->
                LocalDate.parse(semana.toString()).plusDays(diasDepois).toString());

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0].segundaFeira");
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource({
            "limiteInferior, 10.51, dentroDosLimites",
            "limiteSuperior, 10.49, dentroDosLimites",
            "quantidadePrevista, 10.505, quantidadePrevista",
            "limiteInferior, 0.001, limiteInferior",
            "limiteSuperior, 10000000000, limiteSuperior",
            "modelo, ' ', modelo"})
    void valorQueNaoServeEhRecusado(String campo, String valor, String recusado) {
        Map<String, Object> previsao = previsaoValida();
        previsao.put(campo, valor);

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0]." + recusado);
        assertThat(linhas()).isEmpty();
    }

    @Test
    void quantidadeNegativaEhRecusada() {
        Map<String, Object> previsao = previsaoValida();
        previsao.put("quantidadePrevista", -0.01);
        previsao.put("limiteInferior", -5);

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0].quantidadePrevista");
    }

    /** Sem o intervalo, a previsão é um ponto: os dois limites iguais a ela. */
    @Test
    void limitesIguaisAQuantidadeEZeroPassam() {
        Map<String, Object> previsao = previsaoValida();
        previsao.put("quantidadePrevista", 0);
        previsao.put("limiteInferior", 0);
        previsao.put("limiteSuperior", 0);

        gravar(List.of(previsao));

        assertThat(linhas()).hasSize(1);
    }

    /** O H2 guardaria o caractere nulo e o PostgreSQL responderia 500: a API recusa antes, igual nos dois. */
    @ParameterizedTest
    @ValueSource(ints = {0, 100})
    void modeloComCaractereNuloOuMaiorQueAColunaEhRecusado(int enchimento) {
        Map<String, Object> previsao = previsaoValida();
        previsao.put("modelo", "m".repeat(enchimento) + (enchimento == 0 ? "a\0b" : "m"));

        assertCamposInvalidos(enviarLote(List.of(previsao)), "previsoes[0].modelo");
    }

    /** Duas previsões da mesma chave no mesmo lote: qual vale? Gravar uma delas esconderia o erro de quem mandou. */
    @Test
    void loteComAMesmaPrevisaoDuasVezesEhRecusado() {
        Map<String, Object> outra = previsaoValida();
        outra.put("quantidadePrevista", 9.5);

        assertCamposInvalidos(enviarLote(List.of(previsaoValida(), outra)), "previsoes");
        assertThat(linhas()).isEmpty();
    }

    @Test
    void loteVazioAusenteOuGrandeDemaisEhRecusado() {
        assertCamposInvalidos(enviarLote(List.of()), "previsoes");
        assertCamposInvalidos(enviar(HttpMethod.POST, "/api/previsoes/lote", Map.of()), "previsoes");
        assertCamposInvalidos(enviarLote(lote(MAXIMO_DO_LOTE + 1)), "previsoes");
        assertThat(linhas()).isEmpty();
    }

    /** Cada {@code {}} tem 3 bytes e 7 erros. Um erro só quer dizer que nenhum item chegou a ser validado. */
    @Test
    void loteGrandeDemaisEhRecusadoSemValidarOsItens() {
        assertCamposInvalidos(enviarCorpo("{\"previsoes\":[" + "{},".repeat(99_999) + "{}]}"), "previsoes");
    }

    /**
     * Dentro do teto, 1.000 itens vazios cabem em 3 KB: a validação para no item em que chega a 20 erros. Os dois
     * primeiros {@code {}} somam 14, e o terceiro ainda sai com os 7 dele.
     */
    @Test
    void aValidacaoParaNosPrimeirosErros() {
        String[] dosTresPrimeiros = IntStream.range(0, 3).boxed()
                .flatMap(item -> CAMPOS.stream().map(campo -> "previsoes[" + item + "]." + campo)).toArray(String[]::new);

        assertCamposInvalidos(enviarLote(Collections.nCopies(MAXIMO_DO_LOTE, Map.of())), dosTresPrimeiros);
        assertCamposInvalidos(enviarLote(Collections.nCopies(MAXIMO_DO_LOTE, null)),
                IntStream.range(0, 20).mapToObj(item -> "previsoes[" + item + "]").toArray(String[]::new));
    }

    /** O Spring MVC só confere o papel depois da validação: sem o {@code @CanWrite} no caminho dela, a resposta é o 400. */
    @Test
    void quemNaoPodeGravarEhRecusadoAntesDaValidacao() {
        entrarComo("VIEWER");

        assertThat(enviarLote(Collections.nCopies(MAXIMO_DO_LOTE, Map.of())).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(enviarLote(List.of()).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /** Dois itens sem o modelo não são a mesma previsão duas vezes: o erro é o do campo que falta em cada um. */
    @Test
    void itensIncompletosNaoContamComoRepetidos() {
        Map<String, Object> semModelo = previsaoValida();
        semModelo.remove("modelo");

        assertCamposInvalidos(enviarLote(List.of(semModelo, semModelo)), "previsoes[0].modelo", "previsoes[1].modelo");
    }

    @Test
    void corpoDeUmMegabytePassaEComUmByteAMaisEhRecusado() {
        String noTeto = loteNoTetoDoCorpo();

        corpo(HttpStatus.NO_CONTENT, enviarCorpo(noTeto));

        assertThat(corpo(HttpStatus.CONTENT_TOO_LARGE, enviarCorpo(" " + noTeto)))
                .containsEntry("errorCode", "CONTENT_TOO_LARGE").containsEntry("message", "Requisição grande demais");
    }

    /** Sem Content-Length, só contando os bytes: de um stream o HttpClient do JDK não sabe o tamanho e manda em chunks. */
    @Test
    void oTetoValeParaOCorpoSemTamanhoDeclarado() throws Exception {
        String noTeto = loteNoTetoDoCorpo();

        assertThat(enviarEmChunks(noTeto)).isEqualTo(204);
        assertThat(enviarEmChunks(" " + noTeto)).isEqualTo(413);
    }

    @Test
    void aRecusaDizQualItemDoLoteEstaErrado() {
        List<Map<String, Object>> lote = new ArrayList<>(lote(MAXIMO_DO_LOTE));
        lote.getLast().remove("modelo");
        assertCamposInvalidos(enviarLote(lote), "previsoes[999].modelo");

        assertCamposInvalidos(enviarLote(Collections.singletonList(null)), "previsoes[0]");
    }

    /** O Jackson leria um {@code LocalDateTime} com Z ignorando o fuso, e a hora sairia três horas errada. */
    @Test
    void geradoEmSemFusoEhRecusado() {
        Map<String, Object> previsao = previsaoValida();
        previsao.put("geradoEm", "2026-12-28T12:00:00");

        assertThat(corpo(HttpStatus.BAD_REQUEST, enviarLote(List.of(previsao)))).containsEntry("errorCode", "MALFORMED_REQUEST");
    }

    /** O Jackson leria segundos desde 1970, mesmo entre aspas: quem manda milissegundos cairia no ano 58960. */
    @ParameterizedTest
    @ValueSource(strings = {"%d", "%d000", "%d000000", "%d.5", "\"%d\"", "\"\""})
    void geradoEmQueNaoEhUmaDataEscritaEhRecusado(String formato) {
        String numero = formato.formatted(Instant.now().getEpochSecond());
        Map<String, Object> previsao = previsaoValida();
        previsao.put("geradoEm", "GERADO_EM");
        String lote = JSON.writeValueAsString(Map.of("previsoes", List.of(previsao)));

        assertThat(corpo(HttpStatus.BAD_REQUEST, enviarCorpo(lote.replace("\"GERADO_EM\"", numero))))
                .containsEntry("errorCode", "MALFORMED_REQUEST");
        assertThat(linhas()).isEmpty();
    }

    /** Num minuto cheio, os segundos zerados vão escritos: o {@code toString()} os omite, e a API os exige. */
    @Test
    void geradoEmComOFusoLocalEhOMesmoInstante() {
        Instant minutoCheio = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Map<String, Object> previsao = previsaoValida();
        previsao.put("geradoEm", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(minutoCheio.atOffset(ZoneOffset.ofHours(-3))));

        gravar(List.of(previsao));

        previsao.put("geradoEm", minutoCheio.toString());
        assertThat(corpo(HttpStatus.OK, consulta("?produtoId={id}&semanas=1", previsao.get("produtoId"))))
                .containsEntry("content", List.of(previsao));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 53})
    void semanasForaDeUmACinquentaEDuasEhRecusado(int semanas) {
        assertThat(corpo(HttpStatus.BAD_REQUEST, consulta("?produtoId=1&semanas={semanas}", semanas)))
                .containsEntry("errorCode", "INVALID_PARAMETER")
                .containsEntry("message", "O parâmetro 'semanas' deve ficar entre 1 e 52");
    }

    @ParameterizedTest
    @ValueSource(strings = {"?semanas=4", "?produtoId=1", "?produtoId=&semanas=4", "?produtoId=1&semanas=", "?produtoId=1&semanas=x"})
    void consultaSemUmDosParametrosEhRecusada(String parametros) {
        assertThat(corpo(HttpStatus.BAD_REQUEST, consulta(parametros))).containsKey("errorCode");
    }

    @Test
    void consultaDeProdutoQueNaoExisteNaoEhListaVazia() {
        assertThat(corpo(HttpStatus.NOT_FOUND, consulta("?produtoId=999999&semanas=4")))
                .containsEntry("message", "Produto não encontrado com id: '999999'");
    }

    private EntityExchangeResult<Map<String, Object>> enviarCorpo(Object corpo) {
        return enviar(HttpMethod.POST, "/api/previsoes/lote", corpo);
    }

    private int enviarEmChunks(String corpo) throws Exception {
        HttpRequest requisicao = HttpRequest.newBuilder(URI.create("http://localhost:" + porta + "/api/previsoes/lote"))
                .header("Authorization", "Bearer token").header("Content-Type", "application/json")
                .POST(BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(corpo.getBytes(StandardCharsets.UTF_8))))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(requisicao, BodyHandlers.discarding()).statusCode();
        }
    }

    private String loteNoTetoDoCorpo() {
        String lote = JSON.writeValueAsString(Map.of("previsoes", List.of(previsaoValida())));
        return " ".repeat(CORPO_MAXIMO - lote.length()) + lote;
    }
}
