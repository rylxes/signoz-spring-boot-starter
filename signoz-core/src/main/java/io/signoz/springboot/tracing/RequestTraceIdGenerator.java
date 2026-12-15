package io.signoz.springboot.tracing;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.sdk.trace.IdGenerator;

/**
 * Random IDs, except that a root span started through {@link #startWithTraceId} gets the trace
 * ID it is given.
 *
 * <p>A request that arrives with an {@code X-Request-ID} but no {@code traceparent} has always
 * had a trace ID derived from that request ID (the same request ID maps to the same trace ID).
 * Its server span is the root of the trace, and the OTel API has no way to give a root span a
 * chosen trace ID, so the starter's SDK uses this generator. With an application's own
 * {@code OpenTelemetry} bean the hint is ignored and the server span gets a random trace ID.
 */
public final class RequestTraceIdGenerator implements IdGenerator {

    public static final RequestTraceIdGenerator INSTANCE = new RequestTraceIdGenerator();

    private static final ThreadLocal<String> NEXT_TRACE_ID = new ThreadLocal<String>();

    private final IdGenerator delegate = IdGenerator.random();

    private RequestTraceIdGenerator() {
    }

    /** Start {@code builder}'s span, giving it {@code traceId} if it is a root span. */
    static Span startWithTraceId(String traceId, SpanBuilder builder) {
        NEXT_TRACE_ID.set(traceId);
        try {
            return builder.startSpan();
        } finally {
            NEXT_TRACE_ID.remove();
        }
    }

    @Override
    public String generateSpanId() {
        return delegate.generateSpanId();
    }

    @Override
    public String generateTraceId() {
        String hint = NEXT_TRACE_ID.get();
        if (hint != null && TraceId.isValid(hint)) {
            NEXT_TRACE_ID.remove();
            return hint;
        }
        return delegate.generateTraceId();
    }
}
