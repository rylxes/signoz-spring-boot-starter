package io.signoz.springboot.webflux;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.signoz.springboot.tracing.HttpServerSpans;
import io.signoz.springboot.tracing.InMemorySpanExporter;
import io.signoz.springboot.tracing.SigNozTracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TraceIdWebFilter} with {@link HttpServerSpans}: a SERVER span per request, ended when
 * the response is complete. Local SDK with an in-memory exporter, never registered globally.
 */
class TraceIdWebFilterServerSpanTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String CALLER_SPAN = "00f067aa0ba902b7";

    private final InMemorySpanExporter exporter = new InMemorySpanExporter();
    private SdkTracerProvider tracerProvider;
    private TraceIdWebFilter filter;
    private SigNozTracer tracer;

    @BeforeEach
    void setUp() {
        tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetry otel = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
        filter = new TraceIdWebFilter(new HttpServerSpans(otel, Collections.<String>emptyList()));
        tracer = new SigNozTracer(otel);
    }

    @AfterEach
    void tearDown() {
        tracerProvider.shutdown();
        MDC.clear();
    }

    @Test
    void exportsAServerSpanUnderTheCallerWithTheHandlersSpansUnderIt() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/orders/42")
                .header("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01"));

        filter.filter(exchange, ex -> {
            tracer.startSpan("handler").end();
            ex.getAttributes().put(TraceIdWebFilter.ROUTE_ATTRIBUTE, "/orders/{id}");
            ex.getResponse().setStatusCode(HttpStatus.CREATED);
            return Mono.empty();
        }).block();

        SpanData server = exporter.only("GET /orders/{id}");
        assertThat(server.getKind()).isEqualTo(SpanKind.SERVER);
        assertThat(server.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(server.getParentSpanId()).isEqualTo(CALLER_SPAN);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(201L);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("url.path"))).isEqualTo("/orders/42");
        assertThat(exchange.getResponse().getHeaders().getFirst("traceparent"))
                .isEqualTo("00-" + TRACE_ID + "-" + server.getSpanId() + "-01");
        assertThat(exporter.only("handler").getParentSpanId()).isEqualTo(server.getSpanId());
    }

    @Test
    void aFailedRequestEndsOnceTheErrorResponseIsCommitted() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/boom"));

        filter.filter(exchange, ex -> Mono.<Void>error(new IllegalStateException("boom")))
                .onErrorResume(e -> {
                    assertThat(exporter.all()).as("not ended before the error response").isEmpty();
                    return renderError(exchange, HttpStatus.INTERNAL_SERVER_ERROR);
                })
                .block();

        SpanData server = exporter.only("GET");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(500L);
        assertThat(server.getAttributes().get(AttributeKey.stringKey("error.type")))
                .isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    void anErrorRenderedAsA404IsNotAServerError() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/missing"));

        filter.filter(exchange, ex -> Mono.<Void>error(new ResponseStatusException(HttpStatus.NOT_FOUND)))
                .onErrorResume(e -> renderError(exchange, HttpStatus.NOT_FOUND))
                .block();

        SpanData server = exporter.only("GET");
        assertThat(server.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(server.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(404L);
    }

    @Test
    void aCancelledRequestStillEndsItsSpan() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/slow"));

        filter.filter(exchange, ex -> Mono.<Void>never()).subscribe().dispose();

        assertThat(exporter.only("GET").getKind()).isEqualTo(SpanKind.SERVER);
    }

    /** What WebFlux's error handler does after the filter chain failed. */
    private static Mono<Void> renderError(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }
}
