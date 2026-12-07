package io.signoz.springboot.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Configuration properties for jPOS logging under {@code signoz.jpos.*}.
 *
 * <pre>
 * signoz:
 *   jpos:
 *     enabled: true
 *     protect: [2, 35, 45, 102, 103]
 *     wipe: [14, 36, 52, 53, 55, 96, 125, 127.25]
 * </pre>
 *
 * <p>These settings apply to every {@code SigNozJposLogListener} that was not given its own
 * {@code protect} / {@code wipe} properties in the jPOS XML, including listeners Q2 creates
 * from {@code deploy/00_logger.xml}.
 */
@ConfigurationProperties(prefix = "signoz.jpos")
public class SigNozJposProperties {

    /** Default fields kept as first six and last four digits: PAN, track 2, track 1, account ids. */
    public static final List<String> DEFAULT_PROTECT =
            java.util.Collections.unmodifiableList(Arrays.asList("2", "35", "45", "102", "103"));

    /**
     * Default fields replaced in full: expiry, track 3, PIN block, security control (keys), ICC,
     * message security code, network management data and Postilion's ICC data (127.25).
     */
    public static final List<String> DEFAULT_WIPE = java.util.Collections.unmodifiableList(
            Arrays.asList("14", "36", "52", "53", "55", "96", "125", "127.25"));

    /** Whether the starter configures the jPOS listener and publishes these settings to it. */
    private boolean enabled = true;

    /** SLF4J logger the listener writes to. */
    private String loggerName = "SIGNOZ_JPOS";

    /**
     * ISO fields (or subfield paths such as {@code 127.2}) kept as first six and last four digits.
     * Replaces the default list.
     */
    private List<String> protect = new ArrayList<>(DEFAULT_PROTECT);

    /** ISO fields (or subfield paths such as {@code 127.25}) replaced in full. Replaces the default list. */
    private List<String> wipe = new ArrayList<>(DEFAULT_WIPE);

    /**
     * Whether payloads other than ISO messages, strings and exceptions (for example a transaction
     * manager {@code Context}) are written out. They are not masked by field, so they are left out
     * by default and only their class name is logged.
     */
    private boolean includeOtherPayloads = false;

    /** Whether the masked message is also written as jPOS XML, in one record, when the logger is at DEBUG. */
    private boolean xmlAtDebug = true;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getLoggerName() { return loggerName; }
    public void setLoggerName(String loggerName) { this.loggerName = loggerName; }

    public List<String> getProtect() { return protect; }
    public void setProtect(List<String> protect) { this.protect = protect; }

    public List<String> getWipe() { return wipe; }
    public void setWipe(List<String> wipe) { this.wipe = wipe; }

    public boolean isIncludeOtherPayloads() { return includeOtherPayloads; }
    public void setIncludeOtherPayloads(boolean includeOtherPayloads) { this.includeOtherPayloads = includeOtherPayloads; }

    public boolean isXmlAtDebug() { return xmlAtDebug; }
    public void setXmlAtDebug(boolean xmlAtDebug) { this.xmlAtDebug = xmlAtDebug; }
}
