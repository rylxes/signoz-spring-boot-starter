package io.signoz.springboot.webflux;

import io.signoz.springboot.compat.ResponseStatusReader;
import io.signoz.springboot.tracing.HttpServerSpans;
import io.signoz.springboot.tracing.TraceContextCodec;
import io.signoz.springboot.tracing.TraceIdentity;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reactive counterpart of the servlet {@code TraceIdMdcFilter}.
 *
 * <p>For each request it resolves a {@link TraceIdentity} (active OTel span, inbound
 * {@code traceparent}, inbound {@code X-Request-ID}, or fresh IDs), then:
 *
 * <ul>
 *   <li>echoes {@code X-Request-ID} and {@code traceparent} on the response;</li>
 *   <li>stores the identity as the exchange attribute {@link #IDENTITY_ATTRIBUTE};</li>
 *   <li>stores the MDC entries ({@code requestId}, and the snake_case trace keys when
 *       no agent owns them) in the Reactor context under {@link ReactiveMdc#CONTEXT_KEY},
 *       where {@code TracingWebClientFilter} picks them up for outbound calls;</li>
 *   <li>puts the same entries on the thread while the rest of the chain is subscribed;</li>
 *   <li>without an active OTel span, makes the identity the current OTel context for that
 *       subscription too, so spans a handler starts join the request's trace (past a
 *       thread hop, {@code SigNozTracer} finds it through the MDC instead).</li>
 * </ul>
 *
 * <p>Given {@link HttpServerSpans} (no OTel agent), the identity is a SERVER span started for
 * the request and ended when the response is complete: when the chain completes or is
 * cancelled, or, if it fails, once the error handler has committed the error response.
 */
public class TraceIdWebFilter implements WebFilter, Ordered {

    /** Exchange attribute holding the request's {@link TraceIdentity}. */
    public static final String IDENTITY_ATTRIBUTE = TraceIdWebFilter.class.getName() + ".identity";

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 1;

    /** Exchange attribute where WebFlux puts the matched route's {@code PathPattern}. */
    static final String ROUTE_ATTRIBUTE = "org.springframework.web.reactive.HandlerMapping.bestMatchingPattern";

    /** {@code ServerHttpResponse.getRawStatusCode()} is gone in Spring 7. */
    private static final ResponseStatusReader STATUS =
            new ResponseStatusReader(ServerHttpResponse.class, "getRawStatusCode", "getStatusCode");

    private final HttpServerSpans serverSpans;

    /** Resolves and propagates the request's identity without exporting a server span. */
    public TraceIdWebFilter() {
        this(null);
    }

    /** @param serverSpans starts a server span per request; {@code null} for none */
    public TraceIdWebFilter(HttpServerSpans serverSpans) {
        this.serverSpans = serverSpans;
    }

    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        HttpHeaders requestHeaders = request.getHeaders();
        String traceparent = requestHeaders.getFirst(TraceContextCodec.TRACEPARENT_HEADER);
        String requestId = requestHeaders.getFirst(TraceIdentity.REQUEST_ID_HEADER);
        final String method = methodName(request);
        final TraceIdentity identity = serverSpans != null
                ? serverSpans.start(method, request.getURI().getScheme(),
                        request.getPath().pathWithinApplication().value(), traceparent, requestId)
                : TraceIdentity.resolve(traceparent, requestId);

        exchange.getAttributes().put(IDENTITY_ATTRIBUTE, identity);

        HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        responseHeaders.set(TraceIdentity.REQUEST_ID_HEADER, identity.getRequestId());
        responseHeaders.set(TraceContextCodec.TRACEPARENT_HEADER, identity.toTraceparent());

        Mono<Void> handled = ReactiveMdc.scoped(() -> chain.filter(exchange), identity.mdcEntries(), identity);
        return identity.getServerSpan() == null ? handled : endingServerSpan(handled, exchange, identity, method);
    }

    private Mono<Void> endingServerSpan(Mono<Void> handled, final ServerWebExchange exchange,
                                        final TraceIdentity identity, final String method) {
        final AtomicBoolean ended = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final Runnable end = new Runnable() {
            @Override
            public void run() {
                if (ended.compareAndSet(false, true)) {
                    serverSpans.end(identity, method, STATUS.read(exchange.getResponse()),
                            exchange.getAttribute(ROUTE_ATTRIBUTE), failure.get());
                }
            }
        };

        // A failed chain's response is written by the error handler after this filter's Mono
        // has terminated; end the span then, once the final status is known.
        exchange.getResponse().beforeCommit(() -> {
            if (failure.get() != null) {
                end.run();
            }
            return Mono.empty();
        });

        return handled
                .doOnError(failure::set)
                .doFinally(signal -> {
                    if (signal != SignalType.ON_ERROR || exchange.getResponse().isCommitted()) {
                        end.run();
                    }
                });
    }

    private static String methodName(ServerHttpRequest request) {
        HttpMethod method = request.getMethod();
        return method != null ? method.name() : "UNKNOWN";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
