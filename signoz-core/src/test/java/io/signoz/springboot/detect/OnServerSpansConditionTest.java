package io.signoz.springboot.detect;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** When the starter leaves HTTP server spans to Micrometer Tracing or Sleuth. */
class OnServerSpansConditionTest {

    private static final String MICROMETER_OTEL = "io.micrometer.tracing.otel.bridge.OtelTracer";
    private static final String BOOT3_TRACING =
            "org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration";
    private static final String SLEUTH_OTEL = "org.springframework.cloud.sleuth.otel.bridge.OtelTracer";

    private final MockEnvironment env = new MockEnvironment();

    @Test
    void noBridgeOnTheClasspath() {
        assertThat(OnServerSpansCondition.activeTracingBridge(present(), env)).isNull();
    }

    @Test
    void micrometerTracingWithTheOtelBridgeAndBootsTracingAutoConfiguration() {
        assertThat(OnServerSpansCondition.activeTracingBridge(present(MICROMETER_OTEL, BOOT3_TRACING), env))
                .isEqualTo("Micrometer Tracing");
    }

    @Test
    void micrometerTracingSwitchedOff() {
        env.setProperty("management.tracing.enabled", "false");
        assertThat(OnServerSpansCondition.activeTracingBridge(present(MICROMETER_OTEL, BOOT3_TRACING), env)).isNull();
    }

    @Test
    void theOtelBridgeAloneCreatesNoServerSpans() {
        // Without Spring Boot's tracing auto-configuration nothing observes HTTP requests.
        assertThat(OnServerSpansCondition.activeTracingBridge(present(MICROMETER_OTEL), env)).isNull();
    }

    @Test
    void sleuthWithTheOtelBridge() {
        assertThat(OnServerSpansCondition.activeTracingBridge(present(SLEUTH_OTEL), env))
                .isEqualTo("Spring Cloud Sleuth");
        env.setProperty("spring.sleuth.enabled", "false");
        assertThat(OnServerSpansCondition.activeTracingBridge(present(SLEUTH_OTEL), env)).isNull();
    }

    @Test
    void braveBridgesAreNotTheOtelContext() {
        assertThat(OnServerSpansCondition.activeTracingBridge(present(
                "io.micrometer.tracing.brave.bridge.BraveTracer", BOOT3_TRACING,
                "org.springframework.cloud.sleuth.brave.bridge.BraveTracer"), env)).isNull();
    }

    private static OnServerSpansCondition.ClassPresence present(String... classes) {
        final Set<String> names = new HashSet<String>(Arrays.asList(classes));
        return new OnServerSpansCondition.ClassPresence() {
            @Override
            public boolean isPresent(String className) {
                return names.contains(className);
            }
        };
    }
}
