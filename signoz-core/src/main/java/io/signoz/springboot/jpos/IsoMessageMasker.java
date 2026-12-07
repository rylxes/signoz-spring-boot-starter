package io.signoz.springboot.jpos;

import org.jpos.iso.ISOComponent;
import org.jpos.iso.ISOException;
import org.jpos.iso.ISOMsg;

import java.util.List;

/**
 * Masks an ISO 8583 message by field number, on a copy. The message the caller holds is never changed.
 *
 * <ul>
 *   <li><b>protect</b>: digits before a track separator ({@code =} or {@code D}) keep the first six and
 *       last four when there are at least 13, as for a PAN; everything else becomes {@code *}. A
 *       binary value is wiped, because its digits cannot be told apart.</li>
 *   <li><b>wipe</b>: the value becomes {@value #WIPED}.</li>
 * </ul>
 *
 * <p>Fails closed: if a subfield path cannot be resolved, the top-level field that holds it is wiped.
 */
public final class IsoMessageMasker {

    public static final String WIPED = "[WIPED]";

    private IsoMessageMasker() {
    }

    public static ISOMsg mask(ISOMsg original, List<String> protect, List<String> wipe) {
        ISOMsg copy = (ISOMsg) original.clone();
        // The copy is only rendered, never packed. Without a packager, jPOS stores what the masker sets as
        // text; with a binary field packager it would hex-decode "[WIPED]" into junk bytes.
        detachPackagers(copy);
        for (String path : wipe) {
            if (has(copy, path)) {
                set(copy, path, WIPED);
            }
        }
        for (String path : protect) {
            if (!has(copy, path)) {
                continue;
            }
            Object value = value(copy, path);
            set(copy, path, value instanceof String ? protectDigits((String) value) : WIPED);
        }
        return copy;
    }

    /**
     * Keeps the first six and last four digits of a PAN-like value and masks the rest, including
     * everything after a track separator. Values shorter than 13 characters are masked in full.
     */
    public static String protectDigits(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        int separator = -1;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '=' || c == 'D' || c == 'd' || c == '^') {
                separator = i;
                break;
            }
        }
        String pan = separator < 0 ? value : value.substring(0, separator);
        StringBuilder out = new StringBuilder(value.length());
        if (pan.length() >= 13) {
            out.append(pan, 0, 6);
            for (int i = 6; i < pan.length() - 4; i++) {
                out.append('*');
            }
            out.append(pan, pan.length() - 4, pan.length());
        } else {
            for (int i = 0; i < pan.length(); i++) {
                out.append('*');
            }
        }
        if (separator >= 0) {
            out.append(value.charAt(separator));
            for (int i = separator + 1; i < value.length(); i++) {
                out.append('*');
            }
        }
        return out.toString();
    }

    private static void detachPackagers(ISOMsg msg) {
        msg.setPackager(null);
        for (Object child : msg.getChildren().values()) {
            if (child instanceof ISOMsg) {
                detachPackagers((ISOMsg) child);
            }
        }
    }

    private static boolean has(ISOMsg msg, String path) {
        int dot = path.indexOf('.');
        if (dot > 0) {
            // A subfield path through a field that is not a submessage cannot be masked in place, so
            // report it present and let set() wipe the whole top-level field.
            ISOComponent top = msg.getComponent(topLevel(path));
            if (top != null && !(top instanceof ISOMsg)) {
                return true;
            }
        }
        try {
            return msg.hasField(path);
        } catch (RuntimeException e) {
            return msg.hasField(topLevel(path));
        }
    }

    private static Object value(ISOMsg msg, String path) {
        try {
            ISOComponent component = msg.getComponent(path);
            return component == null ? null : component.getValue();
        } catch (ISOException | RuntimeException e) {
            return null;
        }
    }

    private static void set(ISOMsg msg, String path, String masked) {
        if (path.indexOf('.') > 0 && !(msg.getComponent(topLevel(path)) instanceof ISOMsg)) {
            // jPOS would turn the plain field into a submessage; wipe what is really there.
            msg.set(topLevel(path), WIPED);
            return;
        }
        try {
            msg.set(path, masked);
            if (masked.equals(value(msg, path))) {
                return;
            }
        } catch (RuntimeException ignored) {
            // fall through and wipe the whole top-level field
        }
        msg.set(topLevel(path), WIPED);
    }

    private static int topLevel(String path) {
        int dot = path.indexOf('.');
        return Integer.parseInt(dot < 0 ? path : path.substring(0, dot));
    }
}
