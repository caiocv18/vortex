package br.com.vortex.authorization.config;

import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.baggage.propagation.W3CBaggagePropagator;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.quarkus.opentelemetry.runtime.propagation.TextMapPropagatorCustomizer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A suíte roda com o SDK desligado, então o limite é testado sobre os propagadores de verdade, sem subir o Quarkus. */
class TracestateLimitTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-b7ad6b7169203331-01";

    /** Sem o limite, este cabeçalho leva dezenas de segundos para ser lido. A primeira leitura só carrega as classes. */
    @Test
    void aTracestateFullOfSpacesIsDroppedBeforeItIsRead() {
        String tracestate = "a=1" + " ".repeat(64_000) + "b";
        extractParent("a=1");

        SpanContext parent = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> extractParent(tracestate));

        assertEquals(TRACE_ID, parent.getTraceId());
        assertTrue(parent.getTraceState().isEmpty());
    }

    @Test
    void theLimitCountsTheWholeHeader() {
        String twoEntries = "a=" + "x".repeat(200) + ",b=" + "y".repeat(200) + ",c=";
        String atTheLimit = twoEntries + "z".repeat(LimitedTracestatePropagator.MAX_LENGTH - twoEntries.length());

        assertEquals(LimitedTracestatePropagator.MAX_LENGTH, atTheLimit.length());
        assertEquals(3, extractParent(atTheLimit).getTraceState().size());
        assertTrue(extractParent(atTheLimit + "z").getTraceState().isEmpty());
    }

    @Test
    void aRequestWithoutTracestateKeepsItsParent() {
        Context context = limited(W3CTraceContextPropagator.getInstance())
                .extract(Context.root(), Map.of("traceparent", List.of(TRACEPARENT)), new HeaderGetter());

        assertEquals(TRACE_ID, Span.fromContext(context).getSpanContext().getTraceId());
    }

    /** O limite é só do tracestate: a bagagem passa inteira, repetida e maior que ele. */
    @Test
    void theOtherHeadersGoThrough() {
        String longValue = "v".repeat(LimitedTracestatePropagator.MAX_LENGTH + 1);
        Map<String, List<String>> headers = Map.of("baggage", List.of("first=" + longValue, "second=2"));

        Baggage baggage = Baggage.fromContext(
                limited(W3CBaggagePropagator.getInstance()).extract(Context.root(), headers, new HeaderGetter()));

        assertEquals(longValue, baggage.getEntryValue("first"));
        assertEquals("2", baggage.getEntryValue("second"));
    }

    @Test
    void whatTheServiceSendsDoesNotChange() {
        TextMapPropagator propagator = limited(W3CTraceContextPropagator.getInstance());
        Context parent = propagator.extract(Context.root(),
                Map.of("traceparent", List.of(TRACEPARENT), "tracestate", List.of("a=1")), new HeaderGetter());
        Map<String, String> sent = new HashMap<>();

        propagator.inject(parent, sent, Map::put);

        assertEquals(Map.of("traceparent", TRACEPARENT, "tracestate", "a=1"), sent);
        assertEquals(W3CTraceContextPropagator.getInstance().fields(), propagator.fields());
    }

    /** O propagador que lê todos os cabeçalhos, como o do Jaeger, continua vendo os nomes deles. */
    @Test
    void theHeaderNamesGoThrough() {
        Context context = limited(new NameReader())
                .extract(Context.root(), Map.of("uber-trace-id", List.of("1")), new HeaderGetter());

        assertEquals("[uber-trace-id]", Baggage.fromContext(context).getEntryValue("names"));
    }

    private static SpanContext extractParent(String tracestate) {
        Map<String, List<String>> headers = Map.of("traceparent", List.of(TRACEPARENT), "tracestate", List.of(tracestate));
        Context context = limited(W3CTraceContextPropagator.getInstance())
                .extract(Context.root(), headers, new HeaderGetter());
        return Span.fromContext(context).getSpanContext();
    }

    private static TextMapPropagator limited(TextMapPropagator propagator) {
        return new TracestateLimit().customize(new TextMapPropagatorCustomizer.Context() {
            @Override
            public TextMapPropagator propagator() {
                return propagator;
            }

            @Override
            public ConfigProperties otelConfigProperties() {
                throw new UnsupportedOperationException();
            }
        });
    }

    private static final class HeaderGetter implements TextMapGetter<Map<String, List<String>>> {
        @Override
        public Iterable<String> keys(Map<String, List<String>> headers) {
            return headers.keySet();
        }

        @Override
        public String get(Map<String, List<String>> headers, String key) {
            return headers.containsKey(key) ? headers.get(key).getFirst() : null;
        }

        @Override
        public Iterator<String> getAll(Map<String, List<String>> headers, String key) {
            return headers.getOrDefault(key, List.of()).iterator();
        }
    }

    private static final class NameReader implements TextMapPropagator {
        @Override
        public Collection<String> fields() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <C> void inject(Context context, C carrier, TextMapSetter<C> setter) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <C> Context extract(Context context, C carrier, TextMapGetter<C> getter) {
            return Baggage.builder().put("names", getter.keys(carrier).toString()).build().storeInContext(context);
        }
    }
}
