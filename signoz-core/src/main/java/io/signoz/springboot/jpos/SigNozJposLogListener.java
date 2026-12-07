package io.signoz.springboot.jpos;

import org.jpos.core.Configurable;
import org.jpos.core.Configuration;
import org.jpos.iso.ISOComponent;
import org.jpos.iso.ISOException;
import org.jpos.iso.ISOMsg;
import org.jpos.iso.ISOUtil;
import org.jpos.util.LogEvent;
import org.jpos.util.LogListener;
import org.jpos.util.Loggeable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A jPOS {@link LogListener} that writes each jPOS log event to SLF4J as <b>one</b> record, with ISO
 * messages masked by field number first.
 *
 * <p>jPOS's own listeners write multi-line XML to stdout or files. A log collector reading stdout
 * turns every line into its own record, so one message arrives as dozens of records, and nothing
 * masks it. This listener instead writes:
 * <pre>
 * ISO8583 send channel/10.0.0.1:5000 mti=0200 stan=000123 rrn=000000000042 tid=2FLW0001
 *   fields={0=0200, 2=539983******0001, 3=000000, 4=000000001000, 11=000123, 52=[WIPED]}
 * </pre>
 * on one line, with {@code iso_event}, {@code iso_realm}, {@code iso_mti}, {@code iso_stan},
 * {@code iso_rrn}, {@code iso_tid} and {@code iso_rc} in the MDC for that record, so the JSON encoder
 * writes them as fields to filter on. With the logger at DEBUG, the masked message is also written as
 * jPOS XML, again as one record.
 *
 * <p>Declare it in {@code deploy/00_logger.xml} in place of {@code SimpleLogListener} or
 * {@code DailyLogListener}:
 * <pre>{@code
 * <log-listener class="io.signoz.springboot.jpos.SigNozJposLogListener"/>
 * }</pre>
 * or add it to a logger in code: {@code logger.addListener(new SigNozJposLogListener())}. Without its
 * own {@code protect} / {@code wipe} properties it uses {@link JposLogSettings#getDefaults()}, which
 * the starter fills from {@code signoz.jpos.*}.
 *
 * <p>The listener never changes the event: listeners after it see what jPOS logged. It never throws
 * into jPOS; if an event cannot be rendered, it logs a warning without the payload.
 */
public class SigNozJposLogListener implements LogListener, Configurable {

    public static final String MDC_EVENT = "iso_event";
    public static final String MDC_REALM = "iso_realm";
    public static final String MDC_MTI = "iso_mti";
    public static final String MDC_STAN = "iso_stan";
    public static final String MDC_RRN = "iso_rrn";
    public static final String MDC_TID = "iso_tid";
    public static final String MDC_RC = "iso_rc";

    /** MDC key → ISO field it is read from. */
    private static final Map<String, String> SUMMARY_FIELDS = new LinkedHashMap<>();

    static {
        SUMMARY_FIELDS.put(MDC_STAN, "11");
        SUMMARY_FIELDS.put(MDC_RRN, "37");
        SUMMARY_FIELDS.put(MDC_TID, "41");
        SUMMARY_FIELDS.put(MDC_RC, "39");
    }

    /** Settings from the jPOS XML or the constructor; null means use the published defaults. */
    private volatile JposLogSettings own;

    /** Uses {@link JposLogSettings#getDefaults()}, read on every event. */
    public SigNozJposLogListener() {
    }

    /** Uses the given settings and ignores the published defaults. */
    public SigNozJposLogListener(JposLogSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("settings must not be null");
        }
        this.own = settings;
    }

    /**
     * jPOS XML properties {@code protect} and {@code wipe} (space-separated field paths, as in
     * {@code ProtectedLogListener}) replace the published lists for this listener. Without either,
     * the listener keeps following the published defaults.
     */
    @Override
    public void setConfiguration(Configuration cfg) {
        String protect = cfg.get("protect", null);
        String wipe = cfg.get("wipe", null);
        if (protect == null && wipe == null) {
            return;
        }
        JposLogSettings base = JposLogSettings.getDefaults();
        try {
            own = base.withFields(
                    protect == null ? base.getProtect() : JposLogSettings.parseFieldList(protect),
                    wipe == null ? base.getWipe() : JposLogSettings.parseFieldList(wipe));
        } catch (IllegalArgumentException e) {
            // Configurable cannot throw a checked exception here without changing the signature jPOS
            // calls; an unchecked one stops the deploy, which is what bad masking config must do.
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public JposLogSettings getSettings() {
        JposLogSettings settings = own;
        return settings != null ? settings : JposLogSettings.getDefaults();
    }

    @Override
    public LogEvent log(LogEvent ev) {
        if (ev == null) {
            return null;
        }
        JposLogSettings settings = getSettings();
        Logger log = LoggerFactory.getLogger(settings.getLoggerName());
        try {
            write(ev, settings, log);
        } catch (Throwable t) {
            log.warn("ISO8583 could not render a jPOS {} event from {}: {}",
                    ev.getTag(), ev.getRealm(), t.getClass().getName());
        }
        return ev;
    }

    private void write(LogEvent ev, JposLogSettings settings, Logger log) {
        String tag = ev.getTag() == null ? "" : ev.getTag();
        String realm = ev.getRealm() == null ? "" : ev.getRealm();

        List<ISOMsg> masked = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        Throwable error = null;
        List<Object> payload;
        synchronized (ev.getPayLoad()) {
            payload = new ArrayList<>(ev.getPayLoad());
        }
        for (Object item : payload) {
            if (item instanceof ISOMsg) {
                masked.add(IsoMessageMasker.mask((ISOMsg) item, settings.getProtect(), settings.getWipe()));
            } else if (item instanceof Throwable) {
                error = (Throwable) item;
                texts.add(item.getClass().getName() + ": " + oneLine(String.valueOf(((Throwable) item).getMessage())));
            } else if (item instanceof CharSequence || item instanceof Number || item instanceof Boolean
                    || item instanceof Enum) {
                texts.add(oneLine(item.toString()));
            } else if (item != null) {
                texts.add(settings.isIncludeOtherPayloads() ? oneLine(render(item)) : "<" + item.getClass().getName() + ">");
            }
        }

        Level level = level(tag, error);
        if (!level.enabled(log)) {
            return;
        }

        StringBuilder message = new StringBuilder("ISO8583 ").append(tag.isEmpty() ? "event" : tag);
        if (!realm.isEmpty()) {
            message.append(' ').append(realm);
        }
        Map<String, String> mdc = new LinkedHashMap<>();
        mdc.put(MDC_EVENT, tag);
        mdc.put(MDC_REALM, realm);
        if (!masked.isEmpty()) {
            ISOMsg first = masked.get(0);
            String mti = first.getString(0);
            if (mti != null) {
                mdc.put(MDC_MTI, mti);
                message.append(" mti=").append(mti);
            }
            for (Map.Entry<String, String> e : SUMMARY_FIELDS.entrySet()) {
                String value = first.hasField(e.getValue()) ? first.getString(e.getValue()) : null;
                if (value != null) {
                    mdc.put(e.getKey(), value);
                    message.append(' ').append(summaryName(e.getKey())).append('=').append(value);
                }
            }
        }
        for (ISOMsg m : masked) {
            message.append(" fields=").append(fields(m));
        }
        for (String text : texts) {
            message.append(" | ").append(text);
        }

        Map<String, String> previous = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : mdc.entrySet()) {
            previous.put(e.getKey(), MDC.get(e.getKey()));
            MDC.put(e.getKey(), e.getValue());
        }
        try {
            level.log(log, message.toString(), error);
            if (settings.isXmlAtDebug() && !masked.isEmpty() && log.isDebugEnabled()) {
                StringBuilder xml = new StringBuilder("ISO8583 ").append(tag).append(" xml ");
                for (ISOMsg m : masked) {
                    xml.append(render(m));
                }
                log.debug(xml.toString().trim());
            }
        } finally {
            for (Map.Entry<String, String> e : previous.entrySet()) {
                if (e.getValue() == null) {
                    MDC.remove(e.getKey());
                } else {
                    MDC.put(e.getKey(), e.getValue());
                }
            }
        }
    }

    /** {@code {0=0200, 2=539983******0001, 127.25=[WIPED]}}, in field order, subfields flattened. */
    static String fields(ISOMsg msg) {
        Map<String, String> out = new TreeMap<>(SigNozJposLogListener::compareFieldPaths);
        collect(msg, "", out);
        return out.toString();
    }

    private static void collect(ISOMsg msg, String prefix, Map<String, String> out) {
        @SuppressWarnings("unchecked")
        Map<Object, Object> children = msg.getChildren();
        for (Map.Entry<Object, Object> e : children.entrySet()) {
            Object child = e.getValue();
            String key = prefix + e.getKey();
            if (child instanceof ISOMsg) {
                collect((ISOMsg) child, key + ".", out);
            } else if (child instanceof ISOComponent) {
                out.put(key, valueOf((ISOComponent) child));
            }
        }
    }

    /** Orders {@code 2 < 11 < 127.2 < 127.25} by number, part by part. */
    static int compareFieldPaths(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        for (int i = 0; i < Math.min(pa.length, pb.length); i++) {
            int c = Integer.compare(toInt(pa[i]), toInt(pb[i]));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(pa.length, pb.length);
    }

    private static int toInt(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private static String valueOf(ISOComponent component) {
        try {
            Object value = component.getValue();
            if (value instanceof byte[]) {
                return ISOUtil.hexString((byte[]) value);
            }
            return value == null ? "" : value.toString();
        } catch (ISOException e) {
            return "?";
        }
    }

    private static String summaryName(String mdcKey) {
        return mdcKey.substring("iso_".length());
    }

    private static String render(Object item) {
        if (item instanceof Loggeable) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            PrintStream ps;
            try {
                ps = new PrintStream(bytes, true, "UTF-8");
            } catch (UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
            ((Loggeable) item).dump(ps, "");
            ps.flush();
            try {
                return oneLine(bytes.toString("UTF-8"));
            } catch (UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        return oneLine(String.valueOf(item));
    }

    /** Joins lines with a space and drops the indentation, so the record stays one line. */
    static String oneLine(String text) {
        return text.trim().replaceAll("\\s*[\\r\\n]+\\s*", " ");
    }

    private static Level level(String tag, Throwable error) {
        String t = tag.toLowerCase();
        if (t.equals("error") || t.contains("exception") || t.equals("fatal")) {
            return Level.ERROR;
        }
        if (error != null || t.equals("warn") || t.equals("warning") || t.equals("peer-disconnect")) {
            return Level.WARN;
        }
        if (t.equals("debug") || t.equals("trace")) {
            return Level.DEBUG;
        }
        return Level.INFO;
    }

    private enum Level {
        ERROR {
            boolean enabled(Logger l) { return l.isErrorEnabled(); }
            void log(Logger l, String m, Throwable t) { if (t == null) l.error(m); else l.error(m, t); }
        },
        WARN {
            boolean enabled(Logger l) { return l.isWarnEnabled(); }
            void log(Logger l, String m, Throwable t) { if (t == null) l.warn(m); else l.warn(m, t); }
        },
        INFO {
            boolean enabled(Logger l) { return l.isInfoEnabled(); }
            void log(Logger l, String m, Throwable t) { if (t == null) l.info(m); else l.info(m, t); }
        },
        DEBUG {
            boolean enabled(Logger l) { return l.isDebugEnabled(); }
            void log(Logger l, String m, Throwable t) { if (t == null) l.debug(m); else l.debug(m, t); }
        };

        abstract boolean enabled(Logger l);

        abstract void log(Logger l, String m, Throwable t);
    }
}
