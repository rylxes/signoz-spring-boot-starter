package io.signoz.springboot.autoconfigure;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.signoz.springboot.tracing.HttpServerSpans;
import io.signoz.springboot.web.TraceIdMdcFilter;
import io.signoz.springboot.webflux.TraceIdWebFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code signoz.tracing.server-spans.*}: the {@link HttpServerSpans} bean and its wiring into the
 * servlet and WebFlux trace-ID filters. The OpenTelemetry bean is a local SDK (never registered
 * globally) or a no-op, so the starter's own SDK is never initialised.
 */
class ServerSpanAutoConfigurationTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String CALLER_SPAN = "b7ad6b7169203331";

    private final List<SpanData> exported = Collections.synchronizedList(new ArrayList<SpanData>());
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(new SpanExporter() {
                @Override
                public CompletableResultCode export(Collection<SpanData> spans) {
                    exported.addAll(spans);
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
            })).build();
    private final OpenTelemetry localSdk = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SigNozAutoConfiguration.class))
            .withBean("openTelemetry", OpenTelemetry.class, OpenTelemetry::noop);

    @AfterEach
    void tearDown() {
        tracerProvider.shutdown();
    }

    @Test
    void onByDefault() {
        runner.run(ctx -> assertThat(ctx).hasSingleBean(HttpServerSpans.class));
    }

    @Test
    void canBeSwitchedOff() {
        runner.withPropertyValues("signoz.tracing.server-spans.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(HttpServerSpans.class));
    }

    @Test
    void offWithTracing() {
        runner.withPropertyValues("signoz.tracing.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(HttpServerSpans.class));
    }

    @Test
    void theServletFilterExportsAServerSpan() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SigNozAutoConfiguration.class))
                .withBean("openTelemetry", OpenTelemetry.class, () -> localSdk)
                .withPropertyValues("signoz.tracing.server-spans.exclude-paths=/internal/**")
                .run(ctx -> {
                    @SuppressWarnings("unchecked")
                    TraceIdMdcFilter filter = ((FilterRegistrationBean<TraceIdMdcFilter>)
                            ctx.getBean("traceIdMdcFilter")).getFilter();

                    filter.doFilter(inbound("/orders"), new MockHttpServletResponse(), new MockFilterChain());
                    filter.doFilter(inbound("/internal/ping"), new MockHttpServletResponse(), new MockFilterChain());

                    assertThat(exported).hasSize(1);
                    assertThat(exported.get(0).getKind()).isEqualTo(SpanKind.SERVER);
                    assertThat(exported.get(0).getParentSpanId()).isEqualTo(CALLER_SPAN);
                });
    }

    @Test
    void theWebFluxFilterExportsAServerSpan() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SigNozAutoConfiguration.class))
                .withBean("openTelemetry", OpenTelemetry.class, () -> localSdk)
                .run(ctx -> {
                    MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/orders")
                            .header("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01"));

                    ctx.getBean(TraceIdWebFilter.class).filter(exchange, ex -> Mono.empty()).block();

                    assertThat(exported).hasSize(1);
                    assertThat(exported.get(0).getKind()).isEqualTo(SpanKind.SERVER);
                    assertThat(exported.get(0).getParentSpanId()).isEqualTo(CALLER_SPAN);
                });
    }

    private static MockHttpServletRequest inbound(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader("traceparent", "00-" + TRACE_ID + "-" + CALLER_SPAN + "-01");
        return request;
    }
}
