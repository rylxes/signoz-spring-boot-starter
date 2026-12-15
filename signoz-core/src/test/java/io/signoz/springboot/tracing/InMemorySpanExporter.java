package io.signoz.springboot.tracing;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Keeps exported spans for assertions; use with a {@code SimpleSpanProcessor}. */
public final class InMemorySpanExporter implements SpanExporter {

    private final List<SpanData> spans = Collections.synchronizedList(new ArrayList<SpanData>());

    /** The one exported span called {@code name}. */
    public SpanData only(String name) {
        List<SpanData> named = new ArrayList<SpanData>();
        synchronized (spans) {
            for (SpanData s : spans) {
                if (s.getName().equals(name)) {
                    named.add(s);
                }
            }
        }
        assertThat(named).as("spans named %s in %s", name, spans).hasSize(1);
        return named.get(0);
    }

    /** Every span exported so far. */
    public List<SpanData> all() {
        synchronized (spans) {
            return new ArrayList<SpanData>(spans);
        }
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> batch) {
        spans.addAll(batch);
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        return CompletableResultCode.ofSuccess();
    }
}
