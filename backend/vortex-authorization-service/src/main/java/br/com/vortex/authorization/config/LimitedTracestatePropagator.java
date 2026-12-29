package br.com.vortex.authorization.config;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;

import java.util.Collection;
import java.util.Iterator;

/** Um propagador que não vê o {@code tracestate} longo demais. O porquê está em {@link TracestateLimit}. */
record LimitedTracestatePropagator(TextMapPropagator propagator) implements TextMapPropagator {

    /**
     * O tamanho até onde o W3C pede que se propague. Acima dele a especificação recomenda cortar entrada por entrada; aqui o
     * cabeçalho cai inteiro, por simplicidade: nada neste sistema usa o {@code tracestate}, e o pai do trace continua.
     */
    static final int MAX_LENGTH = 512;

    private static final String TRACESTATE = "tracestate";

    @Override
    public Collection<String> fields() {
        return propagator.fields();
    }

    @Override
    public <C> void inject(Context context, C carrier, TextMapSetter<C> setter) {
        propagator.inject(context, carrier, setter);
    }

    @Override
    public <C> Context extract(Context context, C carrier, TextMapGetter<C> getter) {
        return propagator.extract(context, carrier, new LimitedGetter<>(getter));
    }

    private record LimitedGetter<C>(TextMapGetter<C> getter) implements TextMapGetter<C> {

        @Override
        public Iterable<String> keys(C carrier) {
            return getter.keys(carrier);
        }

        @Override
        public String get(C carrier, String key) {
            String value = getter.get(carrier, key);
            return TRACESTATE.equals(key) && value != null && value.length() > MAX_LENGTH ? null : value;
        }

        @Override
        public Iterator<String> getAll(C carrier, String key) {
            return getter.getAll(carrier, key);
        }
    }
}
