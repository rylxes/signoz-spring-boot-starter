package io.signoz.springboot.jpos;

import io.signoz.springboot.properties.SigNozJposProperties;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable settings for {@link SigNozJposLogListener}: which ISO fields are protected (first six and
 * last four kept) or wiped, the SLF4J logger, and what else is written.
 *
 * <p>jPOS creates listeners declared in {@code deploy/00_logger.xml} itself, outside Spring, so the
 * starter publishes the {@code signoz.jpos.*} settings here ({@link #setDefaults}) and a listener with
 * no settings of its own reads them on every event. Before Spring starts, the built-in defaults apply.
 */
public final class JposLogSettings {

    /** A field number or a subfield path: {@code 2}, {@code 127.25}. */
    private static final Pattern FIELD_PATH = Pattern.compile("\\d{1,3}(\\.\\d{1,3})*");

    private static final JposLogSettings BUILT_IN = new JposLogSettings(
            "SIGNOZ_JPOS", SigNozJposProperties.DEFAULT_PROTECT, SigNozJposProperties.DEFAULT_WIPE, false, true);

    private static volatile JposLogSettings defaults = BUILT_IN;

    private final String loggerName;
    private final List<String> protect;
    private final List<String> wipe;
    private final boolean includeOtherPayloads;
    private final boolean xmlAtDebug;

    /**
     * @throws IllegalArgumentException if a field path is not a field number or subfield path, or a
     *                                  field is listed both to protect and to wipe. Masking settings
     *                                  that cannot be applied are rejected, never ignored.
     */
    public JposLogSettings(String loggerName, List<String> protect, List<String> wipe,
                           boolean includeOtherPayloads, boolean xmlAtDebug) {
        if (loggerName == null || loggerName.trim().isEmpty()) {
            throw new IllegalArgumentException("signoz.jpos.logger-name must not be blank");
        }
        this.loggerName = loggerName.trim();
        this.protect = validated("protect", protect);
        this.wipe = validated("wipe", wipe);
        for (String path : this.protect) {
            if (this.wipe.contains(path)) {
                throw new IllegalArgumentException("signoz.jpos: field " + path + " is listed both to protect and to wipe");
            }
        }
        this.includeOtherPayloads = includeOtherPayloads;
        this.xmlAtDebug = xmlAtDebug;
    }

    public static JposLogSettings from(SigNozJposProperties props) {
        return new JposLogSettings(props.getLoggerName(), props.getProtect(), props.getWipe(),
                props.isIncludeOtherPayloads(), props.isXmlAtDebug());
    }

    /** Splits a jPOS-style space- or comma-separated field list, as in {@code ProtectedLogListener}. */
    public static List<String> parseFieldList(String value) {
        List<String> fields = new ArrayList<>();
        if (value != null) {
            for (String token : value.trim().split("[\\s,]+")) {
                if (!token.isEmpty()) {
                    fields.add(token);
                }
            }
        }
        return fields;
    }

    /** The settings used by listeners that were not given their own. */
    public static JposLogSettings getDefaults() {
        return defaults;
    }

    /** Publishes the application's settings to listeners that were not given their own. */
    public static void setDefaults(JposLogSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("settings must not be null");
        }
        defaults = settings;
    }

    /** Restores the built-in defaults, for example when the application context closes. */
    public static void resetDefaults() {
        defaults = BUILT_IN;
    }

    public static JposLogSettings builtIn() {
        return BUILT_IN;
    }

    /** A copy with other protect and wipe lists, keeping everything else. */
    public JposLogSettings withFields(List<String> newProtect, List<String> newWipe) {
        return new JposLogSettings(loggerName, newProtect, newWipe, includeOtherPayloads, xmlAtDebug);
    }

    public String getLoggerName() { return loggerName; }
    public List<String> getProtect() { return protect; }
    public List<String> getWipe() { return wipe; }
    public boolean isIncludeOtherPayloads() { return includeOtherPayloads; }
    public boolean isXmlAtDebug() { return xmlAtDebug; }

    private static List<String> validated(String name, List<String> paths) {
        Set<String> result = new LinkedHashSet<>();
        if (paths != null) {
            for (String raw : paths) {
                String path = raw == null ? "" : raw.trim();
                if (!FIELD_PATH.matcher(path).matches()) {
                    throw new IllegalArgumentException("signoz.jpos." + name + ": '" + raw
                            + "' is not an ISO field number or subfield path such as 2 or 127.25");
                }
                result.add(path);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(result));
    }
}
