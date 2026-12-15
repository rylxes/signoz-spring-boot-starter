package io.signoz.springboot.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.signoz.springboot.annotation.Traced;
import io.signoz.springboot.async.TracingTaskDecorator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code @Traced} and {@link SigNozTracer} spans join the inbound request's trace.
 *
 * <p>Before this was fixed they took their parent from the OTel context only, which the
 * agentless inbound filters never set, so every span was exported as the root of a trace
 * of its own. Uses a local SDK (never registered globally) with an in-memory exporter.
 */
class TracedSpanParentTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    private final InMemoryExporter exporter = new InMemoryExporter();
    private SdkTracerProvider tracerProvider;
    private AnnotationConfigApplicationContext ctx;
    private SigNozTracer tracer;
    private Worker worker;

    @BeforeEach
    void setUp() {
        tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OpenTelemetry otel = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
        ctx = new AnnotationConfigApplicationContext();
        ctx.registerBean("openTelemetry", OpenTelemetry.class, () -> otel);
        ctx.register(TestConfig.class);
        ctx.refresh();
        tracer = ctx.getBean(SigNozTracer.class);
        worker = ctx.getBean(Worker.class);
    }

    @AfterEach
    void tearDown() {
        ctx.close();
        MDC.clear();
    }

    @Test
    void tracedSpanIsAChildOfTheInboundFilterIdentity() {
        TraceIdentity identity = TraceIdentity.resolve("00-" + TRACE_ID + "-" + SPAN_ID + "-01", null);

        try (Scope ignored = identity.makeCurrent()) {
            worker.work();
        }

        SpanData span = exporter.only("worker.work");
        assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(span.getParentSpanId()).isEqualTo(identity.getSpanId());
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    @Test
    void tracedSpanTakesItsParentFromTheMdcWhenNoSpanIsCurrent() {
        // Kafka/SQS/gRPC consumers, @Async on a plain executor and reactive thread hops
        // carry the request's trace in the MDC only.
        MDC.put("trace_id", TRACE_ID);
        MDC.put("span_id", SPAN_ID);
        MDC.put("trace_flags", "01");

        worker.work();

        SpanData span = exporter.only("worker.work");
        assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(span.getParentSpanId()).isEqualTo(SPAN_ID);
    }

    @Test
    void theCurrentSpanWinsOverTheMdc() {
        MDC.put("trace_id", "11111111111111111111111111111111");
        MDC.put("span_id", "2222222222222222");
        Span outer = tracer.startSpan("outer");

        try (Scope ignored = outer.makeCurrent()) {
            worker.work();
        } finally {
            outer.end();
        }

        SpanData inner = exporter.only("worker.work");
        assertThat(inner.getTraceId()).isEqualTo(outer.getSpanContext().getTraceId());
        assertThat(inner.getParentSpanId()).isEqualTo(outer.getSpanContext().getSpanId());
    }

    @Test
    void setNoParentStillStartsANewTrace() {
        MDC.put("trace_id", TRACE_ID);
        MDC.put("span_id", SPAN_ID);

        tracer.spanBuilder("detached").setNoParent().startSpan().end();

        assertThat(exporter.only("detached").getTraceId()).isNotEqualTo(TRACE_ID);
    }

    @Test
    void withoutAnyIdentityASpanIsARoot() {
        tracer.startSpan("root").end();

        assertThat(exporter.only("root").getParentSpanContext().isValid()).isFalse();
    }

    @Test
    void asyncTaskSpanIsAChildOfTheCallersSpan() throws Exception {
        // The MDC still names the request's hop; the @Traced span the task was submitted
        // from is what it should hang under.
        MDC.put("trace_id", TRACE_ID);
        MDC.put("span_id", SPAN_ID);
        TracingTaskDecorator decorator = new TracingTaskDecorator();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Span caller = tracer.startSpan("caller");
        try {
            Runnable task;
            try (Scope ignored = caller.makeCurrent()) {
                task = decorator.decorate(() -> worker.work());
            }
            pool.submit(task).get(5, TimeUnit.SECONDS);
        } finally {
            caller.end();
            pool.shutdown();
        }

        SpanData span = exporter.only("worker.work");
        assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(span.getParentSpanId()).isEqualTo(caller.getSpanContext().getSpanId());
    }

    @Configuration
    @EnableAspectJAutoProxy
    static class TestConfig {
        @Bean
        public SigNozTracer sigNozTracer(OpenTelemetry openTelemetry) {
            return new SigNozTracer(openTelemetry);
        }

        @Bean
        public TracedAspect tracedAspect(SigNozTracer tracer) {
            return new TracedAspect(tracer);
        }

        @Bean
        public Worker worker() {
            return new Worker();
        }
    }

    static class Worker {
        @Traced(operationName = "worker.work")
        public void work() {
        }
    }

    static final class InMemoryExporter implements SpanExporter {
        private final List<SpanData> spans = Collections.synchronizedList(new ArrayList<SpanData>());

        SpanData only(String name) {
            List<SpanData> named = new ArrayList<SpanData>();
            synchronized (spans) {
                for (SpanData s : spans) {
                    if (s.getName().equals(name)) {
                        named.add(s);
                    }
                }
            }
            assertThat(named).hasSize(1);
            return named.get(0);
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
