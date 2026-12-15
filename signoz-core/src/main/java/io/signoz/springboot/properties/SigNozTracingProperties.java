package io.signoz.springboot.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tracing-specific configuration nested under {@code signoz.tracing.*}.
 *
 * <pre>
 * signoz:
 *   tracing:
 *     enabled: true
 *     sample-rate: 1.0
 *     propagation: W3C
 *     server-spans:
 *       enabled: true      # unset: on, unless Micrometer Tracing or Sleuth (OTel bridge) owns them
 *       exclude-paths: [/actuator/**]
 * </pre>
 */
@ConfigurationProperties(prefix = "signoz.tracing")
public class SigNozTracingProperties {

    /** Whether distributed tracing is enabled. Defaults to {@code true}. */
    private boolean enabled = true;

    /**
     * Sampling rate between 0.0 (no sampling) and 1.0 (sample everything).
     * Defaults to {@code 1.0} (100% sampling — suitable for development;
     * reduce for high-traffic production services).
     */
    private double sampleRate = 1.0;

    /** Propagation format for distributed context. */
    public enum PropagationFormat {
        /** W3C TraceContext (default, recommended). */
        W3C,
        /** B3 single-header format (compatible with Zipkin). */
        B3,
        /** B3 multi-header format. */
        B3_MULTI
    }

    private PropagationFormat propagation = PropagationFormat.W3C;

    /**
     * Maximum duration (in milliseconds) to wait for span export on shutdown.
     * Defaults to 5000 ms.
     */
    private long exportTimeoutMs = 5000L;

    /**
     * Batch export schedule delay in milliseconds. Defaults to 1000 ms.
     * Lower values reduce latency; higher values improve throughput.
     */
    private long exportScheduleDelayMs = 1000L;

    /** A SERVER span per inbound HTTP request when the OpenTelemetry Java agent is absent. */
    @NestedConfigurationProperty
    private ServerSpans serverSpans = new ServerSpans();

    // --- Getters & Setters ---

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public double getSampleRate() { return sampleRate; }
    public void setSampleRate(double sampleRate) { this.sampleRate = sampleRate; }

    public PropagationFormat getPropagation() { return propagation; }
    public void setPropagation(PropagationFormat propagation) { this.propagation = propagation; }

    public long getExportTimeoutMs() { return exportTimeoutMs; }
    public void setExportTimeoutMs(long exportTimeoutMs) { this.exportTimeoutMs = exportTimeoutMs; }

    public long getExportScheduleDelayMs() { return exportScheduleDelayMs; }
    public void setExportScheduleDelayMs(long exportScheduleDelayMs) {
        this.exportScheduleDelayMs = exportScheduleDelayMs;
    }

    public ServerSpans getServerSpans() { return serverSpans; }
    public void setServerSpans(ServerSpans serverSpans) { this.serverSpans = serverSpans; }

    /** {@code signoz.tracing.server-spans.*}. */
    public static class ServerSpans {

        /**
         * Whether to export a SERVER span for each inbound HTTP request (without the OpenTelemetry
         * Java agent). Unset means on, unless Micrometer Tracing or Spring Cloud Sleuth with the
         * OpenTelemetry bridge is active, which create their own; {@code true} forces them on.
         */
        private Boolean enabled;

        /** Ant-style request paths that get no server span. Actuator and health checks by default. */
        private List<String> excludePaths = new ArrayList<String>(Arrays.asList(
                "/actuator/**",
                "/health",
                "/health/**",
                "/favicon.ico"
        ));

        public Boolean getEnabled() { return enabled; }
        public void setEnabled(Boolean enabled) { this.enabled = enabled; }

        public List<String> getExcludePaths() { return excludePaths; }
        public void setExcludePaths(List<String> excludePaths) { this.excludePaths = excludePaths; }
    }
}
