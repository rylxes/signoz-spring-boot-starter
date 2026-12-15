package io.signoz.springboot.web;

import io.opentelemetry.context.Scope;
import io.signoz.springboot.tracing.HttpServerSpans;
import io.signoz.springboot.tracing.TraceContextCodec;
import io.signoz.springboot.tracing.TraceIdentity;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;

/**
 * Servlet filter that populates MDC with trace-correlation IDs for every HTTP
 * request, choosing the identity in this priority order:
 *
 * <ol>
 *   <li><b>Active OTEL span</b> — when the OpenTelemetry Java Agent (or SDK) is
 *       present, the agent's {@code traceId}/{@code spanId}/{@code traceFlags}
 *       are used.</li>
 *   <li><b>Inbound W3C {@code traceparent} header</b> — agentless propagation
 *       from an upstream caller. Its {@code traceId} is reused; a fresh
 *       16-hex {@code spanId} is minted for this hop.</li>
 *   <li><b>Inbound {@code X-Request-ID} header</b> — agentless fallback for
 *       callers that don't speak W3C.</li>
 *   <li><b>Freshly minted IDs</b> — when we're the edge of the system.</li>
 * </ol>
 *
 * <p>When no OTel span is active, the identity is also made the current OTel context
 * for the rest of the chain, so spans started by {@code @Traced} or {@code SigNozTracer}
 * are children of this hop's span ID in the inbound trace. With an agent span active the
 * agent owns the context and the filter leaves it alone.
 *
 * <p>Given {@link HttpServerSpans} (no OTel agent), the identity is a SERVER span started for
 * the request instead of a minted span ID, and the span is exported when the response is
 * complete: after the chain returns or, for an asynchronous request, when it completes.
 *
 * <p>Spring Boot 3.x / {@code jakarta.servlet} version.
 *
 * @see io.signoz.springboot.web.TraceIdMdcFilter (SB2 counterpart uses javax.servlet)
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class TraceIdMdcFilter extends OncePerRequestFilter {

    /** Request attribute where Spring MVC puts the matched route pattern. */
    static final String ROUTE_ATTRIBUTE = "org.springframework.web.servlet.HandlerMapping.bestMatchingPattern";

    private final HttpServerSpans serverSpans;

    /** Resolves and propagates the request's identity without exporting a server span. */
    public TraceIdMdcFilter() {
        this(null);
    }

    /** @param serverSpans starts a server span per request; {@code null} for none */
    public TraceIdMdcFilter(HttpServerSpans serverSpans) {
        this.serverSpans = serverSpans;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        // Same resolution as the reactive TraceIdWebFilter, shared via TraceIdentity.
        String traceparent = request.getHeader(TraceContextCodec.TRACEPARENT_HEADER);
        String requestId = request.getHeader(TraceIdentity.REQUEST_ID_HEADER);
        TraceIdentity identity = serverSpans != null
                ? serverSpans.start(request.getMethod(), request.getScheme(), request.getRequestURI(),
                        traceparent, requestId)
                : TraceIdentity.resolve(traceparent, requestId);
        Map<String, String> mdc = identity.mdcEntries();

        for (Map.Entry<String, String> e : mdc.entrySet()) {
            MDC.put(e.getKey(), e.getValue());
        }
        response.setHeader(TraceIdentity.REQUEST_ID_HEADER, identity.getRequestId());
        response.setHeader(TraceContextCodec.TRACEPARENT_HEADER, identity.toTraceparent());

        // Without an active span, the identity also becomes the OTel context, so @Traced and
        // SigNozTracer spans started while handling the request join its trace.
        Throwable failure = null;
        try (Scope ignored = identity.makeCurrent()) {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            for (String key : mdc.keySet()) {
                MDC.remove(key);
            }
            if (identity.getServerSpan() != null) {
                endServerSpan(request, response, identity, failure);
            }
        }
    }

    private void endServerSpan(HttpServletRequest request, HttpServletResponse response,
                               TraceIdentity identity, Throwable failure) {
        if (failure == null && request.isAsyncStarted()) {
            // The response is completed later, on another thread.
            request.getAsyncContext().addListener(new ServerSpanEnder(identity, request, response));
            return;
        }
        serverSpans.end(identity, request.getMethod(), status(response, failure),
                request.getAttribute(ROUTE_ATTRIBUTE), failure);
    }

    /**
     * An exception that escaped the chain becomes a 500 unless the application had already set
     * an error status; until the container writes the error page the response still says 200.
     */
    private static int status(HttpServletResponse response, Throwable failure) {
        int status = response.getStatus();
        return failure != null && status < 400 ? -1 : status;
    }

    /** Ends the server span of an asynchronous request when the request completes. */
    private final class ServerSpanEnder implements AsyncListener {

        private final TraceIdentity identity;
        private final HttpServletRequest request;
        private final HttpServletResponse response;
        private volatile Throwable failure;

        ServerSpanEnder(TraceIdentity identity, HttpServletRequest request, HttpServletResponse response) {
            this.identity = identity;
            this.request = request;
            this.response = response;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            // The filter's own request and response: the async dispatch shares their attributes
            // and status, and the event's may be absent (startAsync() without arguments).
            serverSpans.end(identity, request.getMethod(), status(response, failure),
                    request.getAttribute(ROUTE_ATTRIBUTE), failure);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            // The timeout is handled and the request completed; onComplete follows.
        }

        @Override
        public void onError(AsyncEvent event) {
            failure = event.getThrowable();
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // Listeners are dropped when the request goes asynchronous again.
            event.getAsyncContext().addListener(this);
        }
    }
}
