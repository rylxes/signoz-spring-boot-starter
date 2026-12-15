package io.signoz.springboot.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import org.springframework.util.AntPathMatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Starts and ends a {@link SpanKind#SERVER SERVER} span for each inbound HTTP request when the
 * OpenTelemetry Java agent is absent, so the starter exports the hop itself and not only the
 * spans under it.
 *
 * <p>The inbound filters ({@code TraceIdMdcFilter}, {@code TraceIdWebFilter}) call
 * {@link #start} instead of {@link TraceIdentity#resolve}: the span is a child of the inbound
 * {@code traceparent} (or the root of a new trace), and the returned identity carries its IDs,
 * which the filter writes to the MDC, echoes on the response's {@code traceparent} and makes the
 * current OTel context. {@code @Traced} spans therefore hang under it, and the next service's
 * server span under the outbound call that carried it.
 *
 * <p>Attributes follow the stable HTTP semantic conventions: {@code http.request.method},
 * {@code url.scheme}, {@code url.path}, {@code http.route} (when Spring matched a handler),
 * {@code http.response.status_code} and {@code error.type}. A 5xx response or an exception
 * sets the span status to {@code ERROR}; a 4xx does not (it is the client's error).
 */
public class HttpServerSpans {

    static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");
    static final AttributeKey<String> URL_SCHEME = AttributeKey.stringKey("url.scheme");
    static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");
    static final AttributeKey<String> HTTP_ROUTE = AttributeKey.stringKey("http.route");
    static final AttributeKey<Long> HTTP_RESPONSE_STATUS_CODE = AttributeKey.longKey("http.response.status_code");
    static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");

    /** Instrumentation scope of the server spans. */
    public static final String INSTRUMENTATION_NAME = "io.signoz.springboot.http-server";

    private final Tracer tracer;
    private final List<String> excludePaths;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * @param openTelemetry the SDK to export through
     * @param excludePaths  Ant-style patterns of request paths that get no server span
     */
    public HttpServerSpans(OpenTelemetry openTelemetry, List<String> excludePaths) {
        this.tracer = openTelemetry.getTracer(INSTRUMENTATION_NAME);
        this.excludePaths = excludePaths == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(excludePaths));
    }

    /**
     * Resolve the request's identity, starting a server span for it unless an OTel span is
     * already current (agent, Micrometer Tracing) or the path is excluded; then the identity
     * is {@link TraceIdentity#resolve}'s and {@link TraceIdentity#getServerSpan()} is
     * {@code null}. A started span must be passed to {@link #end} once the response is complete.
     */
    public TraceIdentity start(String method, String scheme, String path,
                               String traceparentHeader, String requestIdHeader) {
        if (Span.current().getSpanContext().isValid() || isExcluded(path)) {
            return TraceIdentity.resolve(traceparentHeader, requestIdHeader);
        }

        SpanBuilder builder = tracer.spanBuilder(method)
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(HTTP_REQUEST_METHOD, method)
                .setAttribute(URL_SCHEME, scheme)
                .setAttribute(URL_PATH, path);

        TraceContextCodec.Parsed parsed = TraceContextCodec.parse(traceparentHeader);
        SpanContext parent = parsed != null ? TraceContextCodec.spanContext(parsed) : SpanContext.getInvalid();
        String requestId = TraceIdentity.trimToNull(requestIdHeader);
        Span span;
        if (parent.isValid()) {
            span = builder.setParent(Context.current().with(Span.wrap(parent))).startSpan();
        } else if (requestId != null) {
            span = RequestTraceIdGenerator.startWithTraceId(
                    TraceIdentity.traceIdForRequestId(requestId), builder.setNoParent());
        } else {
            span = builder.setNoParent().startSpan();
        }

        // A no-op tracer (OpenTelemetry.noop(), or an SDK that is shut down) hands back the
        // parent's context or an invalid one: there is no span of our own to report, so keep
        // the minted hop identity.
        SpanContext started = span.getSpanContext();
        if (!started.isValid() || started.getSpanId().equals(parent.getSpanId())) {
            return TraceIdentity.resolve(traceparentHeader, requestIdHeader);
        }
        return TraceIdentity.forServerSpan(span, requestIdHeader);
    }

    /**
     * End the identity's server span, if it has one.
     *
     * @param method the request method, for the span name
     * @param status the response status, or a value {@code <= 0} if unknown; an unknown status
     *               with an {@code error} is reported as 500 (the error escaped the application)
     * @param route  the matched route pattern ({@code /orders/{id}}), or {@code null}
     * @param error  the exception the request failed with, or {@code null}; ignored when the
     *               final status is below 500 (an error handler turned it into a client error)
     */
    public void end(TraceIdentity identity, String method, int status, Object route, Throwable error) {
        Span span = identity.getServerSpan();
        if (span == null) {
            return;
        }
        if (route != null) {
            String pattern = route.toString();
            span.setAttribute(HTTP_ROUTE, pattern);
            span.updateName(method + " " + pattern);
        }
        if (status <= 0 && error != null) {
            status = 500;
        }
        if (status > 0) {
            span.setAttribute(HTTP_RESPONSE_STATUS_CODE, (long) status);
        }
        if (status >= 500) {
            if (error != null) {
                span.recordException(error);
                span.setAttribute(ERROR_TYPE, error.getClass().getName());
            } else {
                span.setAttribute(ERROR_TYPE, String.valueOf(status));
            }
            if (error != null && error.getMessage() != null) {
                span.setStatus(StatusCode.ERROR, error.getMessage());
            } else {
                span.setStatus(StatusCode.ERROR);
            }
        }
        span.end();
    }

    private boolean isExcluded(String path) {
        if (path == null) {
            return false;
        }
        for (String pattern : excludePaths) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
}
