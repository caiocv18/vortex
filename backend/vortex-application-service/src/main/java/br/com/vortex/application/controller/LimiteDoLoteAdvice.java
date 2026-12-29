package br.com.vortex.application.controller;

import br.com.vortex.application.dto.PrevisaoLoteDTO;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

/**
 * O teto do corpo de um lote de previsões. O Tomcat não limita JSON, e o Spring MVC lê o corpo antes de o controller
 * conferir o papel: sem o teto, até quem não pode gravar esgotaria a memória com um lote só.
 */
@ControllerAdvice
class LimiteDoLoteAdvice extends RequestBodyAdviceAdapter {

    /** Sobra para {@value PrevisaoLoteDTO#MAXIMO} previsões, que não passam de uns 800 bytes cada uma. */
    static final int CORPO_MAXIMO_BYTES = 1024 * 1024;

    @Override
    public boolean supports(MethodParameter parametro, Type tipo, Class<? extends HttpMessageConverter<?>> conversor) {
        return tipo == PrevisaoLoteDTO.class;
    }

    /** Conta os bytes que chegam, e não o Content-Length, que um corpo em chunks não tem. */
    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage requisicao, MethodParameter parametro, Type tipo,
                                           Class<? extends HttpMessageConverter<?>> conversor) throws IOException {
        byte[] corpo = requisicao.getBody().readNBytes(CORPO_MAXIMO_BYTES + 1);
        if (corpo.length > CORPO_MAXIMO_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(corpo);
            }

            @Override
            public HttpHeaders getHeaders() {
                return requisicao.getHeaders();
            }
        };
    }
}
