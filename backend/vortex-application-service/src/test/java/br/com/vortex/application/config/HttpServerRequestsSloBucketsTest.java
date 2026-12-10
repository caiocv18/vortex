package br.com.vortex.application.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;

/**
 * O SLO de latência dos relatórios (95% abaixo de 300 ms, docs/observability e ADR 0014) e as regras de burn rate
 * leem o bucket {@code le="300"} de {@code http_server_requests_milliseconds_bucket}. Sem a propriedade
 * {@code management.metrics.distribution.slo.http.server.requests}, o Timer sai só com o bucket {@code +Inf} e as
 * regras ficam sem dado, o que o {@code noDataState=OK} esconderia: este teste é o que falha no lugar delas.
 *
 * <p>O Timer é registrado com o nome do Spring MVC no registro do contexto, que aplica o filtro das propriedades
 * a qualquer medidor com esse nome; assim o teste prova a configuração sem depender de exportar nada.
 */
@SpringBootTest
@ActiveProfiles("test")
class HttpServerRequestsSloBucketsTest {

    @Autowired
    private MeterRegistry registry;

    @Test
    void httpServerRequestsCarriesTheSloBuckets() {
        Timer timer = Timer.builder("http.server.requests")
                .tag("uri", "/api/relatorios/lucro-por-produto")
                .tag("method", "GET")
                .tag("status", "200")
                .register(registry);
        timer.record(250, TimeUnit.MILLISECONDS);
        timer.record(400, TimeUnit.MILLISECONDS);

        CountAtBucket[] buckets = timer.takeSnapshot().histogramCounts();

        assertThat(Arrays.stream(buckets).map(bucket -> bucket.bucket(TimeUnit.MILLISECONDS)))
                .containsExactly(100.0, 300.0, 500.0, 1000.0);
        // Cumulativo, como o Prometheus lê: 250 ms cai no de 300 ms, 400 ms só a partir do de 500 ms
        assertThat(Arrays.stream(buckets).map(CountAtBucket::count)).containsExactly(0.0, 1.0, 2.0, 2.0);
    }
}
