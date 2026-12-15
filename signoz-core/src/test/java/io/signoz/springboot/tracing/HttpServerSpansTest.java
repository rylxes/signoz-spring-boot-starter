package io.signoz.springboot.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link HttpServerSpans}: the hop's server span is exported, under the caller's span, with the
 * request's spans under it. Uses a local SDK (never registered globally) with an in-memory
 * exporter and the starter's {@link RequestTraceIdGenerator}.
 */
class HttpServerSpansTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String CALLER_SPAN = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01";

    private final InMemorySpanExporter exporter = new InMemorySpanExporter();
    private SdkTracerProvider tracerProvider;
    private HttpServerSpans serverSpans;
    private SigNozTracer tracer;

    @BeforeEach
    void setUp() {
        tracerProvider = SdkTracerProvider.builder()
                .setIdGenerator(RequestTraceIdGenerator.INSTANCE)
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetry otel = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
        serverSpans = new HttpServerSpans(otel, Arrays.asList("/actuator/**"));
        tracer = new SigNozTracer(otel);
    }

    @AfterEach
    void tearDown() {
        tracerProvider.shutdown();
    }

    @Test
    void serverSpanIsAChildOfTheCallerAndTheParentOfTheRequestsSpans() {
        TraceIdentity identity = serverSpans.start("GET", "http", "/orders/42", TRACEPARENT, null);
        try (Scope ignored = identity.makeCurrent()) {
            tracer.startSpan("handler").end();
        }
        serverSpans.end(identity, "GET", 200, "/orders/{id}", null);

        SpanData server = exporter.only("GET /orders/{id}");
        assertThat(server.getKind()).isEqualTo(SpanKind.SERVER);
        assertThat(server.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(server.getParentSpanId()).isEqualTo(CALLER_SPAN);
        assertThat(server.getParentSpanContext().isRemote()).isTrue();
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("http.request.method"))).isEqualTo("GET");
        assertThat(server.getAttributes().get(AttributeKey.stringKey("url.scheme"))).isEqualTo("http");
        assertThat(server.getAttributes().get(AttributeKey.stringKey("url.path"))).isEqualTo("/orders/42");
        assertThat(server.getAttributes().get(AttributeKey.stringKey("http.route"))).isEqualTo("/orders/{id}");
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(200L);

        // The identity the filter logs and answers with is the exported span.
        assertThat(identity.getSpanId()).isEqualTo(server.getSpanId());
        assertThat(identity.toTraceparent()).isEqualTo("00-" + TRACE_ID + "-" + server.getSpanId() + "-01");
        assertThat(identity.mdcEntries()).containsEntry("span_id", server.getSpanId());

        SpanData handler = exporter.only("handler");
        assertThat(handler.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(handler.getParentSpanId()).isEqualTo(server.getSpanId());
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    @Test
    void withoutARouteTheSpanIsNamedAfterTheMethod() {
        TraceIdentity identity = serverSpans.start("POST", "https", "/nowhere", null, null);
        serverSpans.end(identity, "POST", 404, null, null);

        SpanData server = exporter.only("POST");
        assertThat(server.getParentSpanContext().isValid()).isFalse();
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(identity.getRequestId()).isEqualTo(server.getTraceId());
    }

    @Test
    void anXRequestIdKeepsTheTraceIdDerivedFromIt() {
        String expected = TraceIdentity.resolve(null, "order-42").getTraceId();

        TraceIdentity first = serverSpans.start("GET", "http", "/orders", null, "order-42");
        serverSpans.end(first, "GET", 200, null, null);
        TraceIdentity second = serverSpans.start("GET", "http", "/orders", null, "order-42");
        serverSpans.end(second, "GET", 200, null, null);

        assertThat(exporter.all()).hasSize(2).allSatisfy(span -> {
            assertThat(span.getTraceId()).isEqualTo(expected);
            assertThat(span.getParentSpanContext().isValid()).isFalse();
        });
        assertThat(first.getRequestId()).isEqualTo("order-42");
        assertThat(first.getSpanId()).isNotEqualTo(second.getSpanId());

        // The hint is used once: a later root span gets a random trace ID.
        tracer.startSpan("later").end();
        assertThat(exporter.only("later").getTraceId()).isNotEqualTo(expected);
    }

    @Test
    void aServerErrorMarksTheSpan() {
        TraceIdentity identity = serverSpans.start("GET", "http", "/down", null, null);
        serverSpans.end(identity, "GET", 503, null, null);

        SpanData server = exporter.only("GET");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("error.type"))).isEqualTo("503");
    }

    @Test
    void anEscapedExceptionIsA500WithTheExceptionRecorded() {
        TraceIdentity identity = serverSpans.start("GET", "http", "/boom", null, null);
        serverSpans.end(identity, "GET", -1, null, new IllegalStateException("boom"));

        SpanData server = exporter.only("GET");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getStatus().getDescription()).isEqualTo("boom");
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(500L);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("error.type")))
                .isEqualTo(IllegalStateException.class.getName());
        assertThat(server.getEvents()).extracting(EventData::getName).containsExactly("exception");
    }

    @Test
    void anExceptionHandledAsAClientErrorLeavesTheStatusUnset() {
        TraceIdentity identity = serverSpans.start("GET", "http", "/missing", null, null);
        serverSpans.end(identity, "GET", 404, null, new IllegalArgumentException("no such order"));

        SpanData server = exporter.only("GET");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(server.getEvents()).isEmpty();
    }

    @Test
    void noServerSpanWhenASpanIsAlreadyCurrent() {
        // The agent's or Micrometer Tracing's server span: it owns the hop.
        Span outer = tracer.startSpan("outer", SpanKind.SERVER);
        TraceIdentity identity;
        try (Scope ignored = outer.makeCurrent()) {
            identity = serverSpans.start("GET", "http", "/orders", TRACEPARENT, null);
        }
        serverSpans.end(identity, "GET", 200, null, null);
        outer.end();

        assertThat(identity.getServerSpan()).isNull();
        assertThat(identity.isAgentPopulated()).isTrue();
        assertThat(identity.getSpanId()).isEqualTo(outer.getSpanContext().getSpanId());
        assertThat(exporter.all()).extracting(SpanData::getName).containsExactly("outer");
    }

    @Test
    void excludedPathsGetNoServerSpan() {
        TraceIdentity identity = serverSpans.start("GET", "http", "/actuator/health", TRACEPARENT, null);
        serverSpans.end(identity, "GET", 200, null, null);

        assertThat(identity.getServerSpan()).isNull();
        assertThat(identity.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(exporter.all()).isEmpty();
    }

    @Test
    void aNoopOpenTelemetryKeepsTheMintedHopIdentity() {
        HttpServerSpans noop = new HttpServerSpans(OpenTelemetry.noop(), Collections.<String>emptyList());

        TraceIdentity identity = noop.start("GET", "http", "/orders", TRACEPARENT, null);

        assertThat(identity.getServerSpan()).isNull();
        assertThat(identity.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(identity.getSpanId()).matches("[0-9a-f]{16}").isNotEqualTo(CALLER_SPAN);
    }
}
