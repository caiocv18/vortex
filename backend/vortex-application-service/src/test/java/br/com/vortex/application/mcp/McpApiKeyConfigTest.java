package br.com.vortex.application.mcp;

import br.com.vortex.application.config.security.McpApiKeyFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A API key fraca para o boot, e a vazia não vale nem para um header também vazio. */
class McpApiKeyConfigTest {

    @Test
    void aChaveFracaParaOBootSemAparecerNaMensagem() {
        String fraca = "x".repeat(31);

        assertThatThrownBy(() -> new McpServerConfig(fraca)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VORTEX_MCP_API_KEY tem menos de 32").hasMessageNotContaining(fraca);
    }

    @Test
    void aChaveVaziaOuCom32CaracteresSobe() {
        assertThatCode(() -> new McpServerConfig("")).doesNotThrowAnyException();
        assertThatCode(() -> new McpServerConfig("x".repeat(32))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "qualquer"})
    void semChaveConfiguradaNenhumHeaderEntra(String recebida) throws Exception {
        McpApiKeyFilter filtro = new McpApiKeyFilter("", (req, res, e) -> res.setStatus(401));
        MockHttpServletRequest requisicao = new MockHttpServletRequest("POST", "/mcp");
        requisicao.addHeader(McpApiKeyFilter.HEADER, recebida);
        MockHttpServletResponse resposta = new MockHttpServletResponse();
        MockFilterChain cadeia = new MockFilterChain();

        filtro.doFilter(requisicao, resposta, cadeia);

        assertThat(resposta.getStatus()).isEqualTo(401);
        assertThat(cadeia.getRequest()).isNull();
    }
}
