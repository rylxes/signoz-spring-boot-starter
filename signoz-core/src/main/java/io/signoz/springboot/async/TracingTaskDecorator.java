package io.signoz.springboot.async;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.signoz.springboot.detect.AgentDetector;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;

/**
 * A {@link TaskDecorator} that propagates the SLF4J {@link MDC} context and the
 * OpenTelemetry {@link Context} from the calling thread to the async worker thread.
 *
 * <p>This ensures that trace IDs, user context, and any other MDC entries set by
 * upstream filters are available in {@code @Async} methods and thread-pool tasks, and
 * that spans started there ({@code @Traced}, {@code SigNozTracer}) are children of the
 * caller's span. With the OpenTelemetry Java agent, the agent propagates the OTel context
 * itself and only the MDC is copied.
 *
 * <p>Usage: register this decorator on a {@code ThreadPoolTaskExecutor} via
 * {@code executor.setTaskDecorator(new TracingTaskDecorator())}.
 */
public class TracingTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        Map<String, String> contextMap = MDC.getCopyOfContextMap();
        Context otelContext = AgentDetector.isAgentPresent() ? null : Context.current();
        return new Runnable() {
            @Override
            public void run() {
                if (contextMap != null) {
                    MDC.setContextMap(contextMap);
                }
                Scope scope = otelContext != null ? otelContext.makeCurrent() : Scope.noop();
                try {
                    runnable.run();
                } finally {
                    scope.close();
                    MDC.clear();
                }
            }
        };
    }
}
