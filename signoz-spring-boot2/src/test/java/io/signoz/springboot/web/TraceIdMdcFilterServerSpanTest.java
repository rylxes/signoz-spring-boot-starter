package io.signoz.springboot.web;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.signoz.springboot.tracing.HttpServerSpans;
import io.signoz.springboot.tracing.SigNozTracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link TraceIdMdcFilter} with {@link HttpServerSpans}: a SERVER span per request, the parent
 * of the handler's spans and the child of the caller's. Local SDK, never registered globally.
 */
class TraceIdMdcFilterServerSpanTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String CALLER_SPAN = "b7ad6b7169203331";
    private static final String ROUTE = "org.springframework.web.servlet.HandlerMapping.bestMatchingPattern";

    private final Exporter exporter = new Exporter();
    private SdkTracerProvider tracerProvider;
    private TraceIdMdcFilter filter;
    private SigNozTracer tracer;

    @BeforeEach
    void setUp() {
        tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetry otel = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
        filter = new TraceIdMdcFilter(new HttpServerSpans(otel, Collections.singletonList("/actuator/**")));
        tracer = new SigNozTracer(otel);
    }

    @AfterEach
    void tearDown() {
        tracerProvider.shutdown();
        MDC.clear();
    }

    @Test
    void exportsAServerSpanUnderTheCallerWithTheHandlersSpansUnderIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/42");
        request.addHeader("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> loggedSpanId = new AtomicReference<>();

        filter.doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                loggedSpanId.set(MDC.get("span_id"));
                tracer.startSpan("handler").end();
                req.setAttribute(ROUTE, "/orders/{id}");
                ((MockHttpServletResponse) res).setStatus(201);
            }
        });

        SpanData server = exporter.only("GET /orders/{id}");
        assertThat(server.getKind()).isEqualTo(SpanKind.SERVER);
        assertThat(server.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(server.getParentSpanId()).isEqualTo(CALLER_SPAN);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(201L);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("http.route"))).isEqualTo("/orders/{id}");
        assertThat(loggedSpanId.get()).isEqualTo(server.getSpanId());
        assertThat(response.getHeader("traceparent")).isEqualTo("00-" + TRACE_ID + "-" + server.getSpanId() + "-01");
        assertThat(exporter.only("handler").getParentSpanId()).isEqualTo(server.getSpanId());
    }

    @Test
    void anExceptionThatEscapesIsAServerError() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/orders");

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                throw new IllegalStateException("boom");
            }
        })).hasMessage("boom");

        SpanData server = exporter.only("POST");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(500L);
        assertThat(MDC.get("trace_id")).isNull();
    }

    @Test
    void anAsyncRequestEndsItsSpanWhenItCompletes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/deferred");
        request.setAsyncSupported(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                req.startAsync();
            }
        });
        assertThat(exporter.all()).as("still running").isEmpty();

        request.setAttribute(ROUTE, "/deferred");
        response.setStatus(503);
        ((MockAsyncContext) request.getAsyncContext()).complete();

        SpanData server = exporter.only("GET /deferred");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(503L);
    }

    @Test
    void excludedPathsGetNoServerSpan() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        request.addHeader("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(exporter.all()).isEmpty();
        assertThat(response.getHeader("traceparent")).startsWith("00-" + TRACE_ID + "-");
    }

    static final class Exporter implements SpanExporter {
        private final List<SpanData> spans = Collections.synchronizedList(new ArrayList<>());

        SpanData only(String name) {
            List<SpanData> named = all().stream().filter(s -> s.getName().equals(name))
                    .collect(Collectors.toList());
            assertThat(named).as("spans named %s in %s", name, spans).hasSize(1);
            return named.get(0);
        }

        List<SpanData> all() {
            synchronized (spans) {
                return new ArrayList<>(spans);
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
}
