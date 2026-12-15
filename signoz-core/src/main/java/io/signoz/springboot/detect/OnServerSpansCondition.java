package io.signoz.springboot.detect;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

/**
 * Matches when the starter should export its own HTTP server spans
 * ({@code signoz.tracing.server-spans.enabled}):
 *
 * <ul>
 *   <li>{@code true} or {@code false}: as set;</li>
 *   <li>unset: unless Micrometer Tracing (Spring Boot 3) or Spring Cloud Sleuth (Spring Boot 2)
 *       runs with its OpenTelemetry bridge. Their HTTP observation creates a server span for
 *       every request in the same OTel context, and a second one from the starter would
 *       duplicate it.</li>
 * </ul>
 *
 * <p>The check looks at the classpath and properties rather than beans, so it does not depend
 * on the order in which auto-configurations register them. Combine with
 * {@link OnMissingAgentCondition}: with the agent, the agent's server span is used.
 */
public class OnServerSpansCondition implements Condition {

    public static final String PROPERTY = "signoz.tracing.server-spans.enabled";

    private static final Logger log = LoggerFactory.getLogger(OnServerSpansCondition.class);

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String explicit = context.getEnvironment().getProperty(PROPERTY);
        if (explicit != null && !explicit.trim().isEmpty()) {
            return Boolean.parseBoolean(explicit.trim());
        }
        final ClassLoader classLoader = context.getClassLoader();
        String bridge = activeTracingBridge(new ClassPresence() {
            @Override
            public boolean isPresent(String className) {
                return ClassUtils.isPresent(className, classLoader);
            }
        }, context.getEnvironment());
        if (bridge != null) {
            log.info("[SigNoz] {} creates the HTTP server spans; the starter adds none "
                    + "(set {}=true to add them anyway)", bridge, PROPERTY);
            return false;
        }
        return true;
    }

    /**
     * The name of the tracing library that creates HTTP server spans through the OTel bridge,
     * or {@code null} when none is active.
     */
    static String activeTracingBridge(ClassPresence classes, PropertyResolver env) {
        if (classes.isPresent("io.micrometer.tracing.otel.bridge.OtelTracer")
                && (classes.isPresent("org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration")
                    || classes.isPresent("org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration"))
                && !"false".equalsIgnoreCase(env.getProperty("management.tracing.enabled", "true").trim())) {
            return "Micrometer Tracing";
        }
        if (classes.isPresent("org.springframework.cloud.sleuth.otel.bridge.OtelTracer")
                && !"false".equalsIgnoreCase(env.getProperty("spring.sleuth.enabled", "true").trim())) {
            return "Spring Cloud Sleuth";
        }
        return null;
    }

    /** Class lookup, replaceable in tests. */
    interface ClassPresence {
        boolean isPresent(String className);
    }
}
