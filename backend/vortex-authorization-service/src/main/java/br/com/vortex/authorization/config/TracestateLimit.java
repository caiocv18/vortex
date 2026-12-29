package br.com.vortex.authorization.config;

import io.opentelemetry.context.propagation.TextMapPropagator;
import io.quarkus.opentelemetry.runtime.propagation.TextMapPropagatorCustomizer;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Descarta um {@code tracestate} longo antes de o OpenTelemetry o ler. Com a telemetria ligada o cabeçalho é lido em
 * qualquer requisição, antes do login, e o opentelemetry-api que a plataforma do Quarkus traz gasta tempo quadrático com
 * uma sequência longa de espaços nele (GHSA-ccrj-gw8r-854m): um cabeçalho de 16 KB prendia a CPU por segundos. Fixar só a
 * API corrigida não serve, porque o SDK da plataforma não sobe com ela. Esta classe sai quando a plataforma trouxer o
 * opentelemetry-api 1.67.0 ou mais novo.
 */
@ApplicationScoped
public class TracestateLimit implements TextMapPropagatorCustomizer {

    @Override
    public TextMapPropagator customize(Context context) {
        return new LimitedTracestatePropagator(context.propagator());
    }
}
