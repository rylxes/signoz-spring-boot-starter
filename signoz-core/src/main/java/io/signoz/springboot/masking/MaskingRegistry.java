package io.signoz.springboot.masking;

import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Central registry that maps field names and patterns to their {@link MaskingStrategy}.
 *
 * <p>At startup it merges:
 * <ol>
 *   <li>Built-in rules for common sensitive fields (password, creditCard, ssn, etc.)</li>
 *   <li>User-configured field names from {@code signoz.logging.masked-fields}</li>
 *   <li>User-configured regex patterns from {@code signoz.logging.custom-patterns}</li>
 * </ol>
 *
 * <p>Consumers call {@link #mask(String, String)} to mask a value by field name,
 * or {@link #maskMessage(String)} to scan a free-form log message for patterns.
 *
 * <p><b>How field names match.</b> Names are compared after {@linkplain #normalizeFieldName
 * normalisation}: lower-cased, with {@code _}, {@code -} and {@code .} removed. So
 * {@code access_token}, {@code accessToken}, {@code access-token} and {@code ACCESS_TOKEN} are all
 * the same field, and one entry in {@code masked-fields} covers every spelling. A name with no
 * entry of its own is still masked in full when it ends with one of
 * {@code signoz.logging.masked-field-suffixes} ({@code auth_token}, {@code clientSecret},
 * {@code X-Amz-Signature}); an entry of its own, with its own strategy, always wins.
 */
@Component
public class MaskingRegistry {

    /** Normalised field name → strategy (see {@link #normalizeFieldName}). */
    private final Map<String, MaskingStrategy> fieldStrategies = new HashMap<String, MaskingStrategy>();

    /** Normalised name endings from {@code field-endings}, each with its own strategy. */
    private final Map<String, MaskingStrategy> fieldEndings = new LinkedHashMap<String, MaskingStrategy>();

    /** Normalised name endings that make an otherwise unlisted field sensitive. */
    private final List<String> sensitiveSuffixes = new ArrayList<String>();

    /** Strategy for fields matched only by a suffix. */
    private static final MaskingStrategy SUFFIX_MATCH_STRATEGY = new FullMaskingStrategy();

    /** Ordered list of regex strategies applied to free-form messages. */
    private final List<RegexMaskingStrategy> messagePatterns = new ArrayList<RegexMaskingStrategy>();

    private final boolean maskEnabled;

    public MaskingRegistry(SigNozLoggingProperties loggingProps) {
        this.maskEnabled = loggingProps.isMaskEnabled();

        if (!maskEnabled) {
            return;
        }

        // Precedence, least to most specific. Later stages overwrite earlier ones:
        //   1. built-in card defaults
        //   2. masked-fields          - the flat "mask these entirely" list
        //   3. profiles               - a curated policy, so it refines the flat list
        //                               (pci gives cardPan partial:6:4 rather than full)
        //   4. field-strategies       - explicit per-field override, always wins
        // A name with no entry from 1-4 is then matched by ending: field-endings (each with its own strategy),
        // then masked-field-suffixes (masked in full).

        // 1. Built-in card defaults (show last 4).
        PartialMaskingStrategy partialCard = new PartialMaskingStrategy(0, 4, '*');
        for (String cardField : new String[]{"creditcard", "cardnumber", "card_number", "pan"}) {
            putField(cardField, partialCard);
        }

        // 2. User-configured field names, masked in full.
        FullMaskingStrategy full = new FullMaskingStrategy();
        for (String field : loggingProps.getMaskedFields()) {
            putField(field, full);
        }

        // 3. Curated profiles.
        for (String profile : loggingProps.getProfiles()) {
            for (Map.Entry<String, MaskingStrategy> entry : MaskingProfiles.get(profile).entrySet()) {
                putField(entry.getKey(), entry.getValue());
            }
        }

        // 4. Explicit per-field strategies. Parse errors surface at startup rather than degrading
        //    to no masking at runtime.
        for (Map.Entry<String, String> entry : loggingProps.getFieldStrategies().entrySet()) {
            putField(entry.getKey(), MaskingStrategySpec.parse(entry.getValue()));
        }

        // 5. Configured name endings, each with its own strategy (field-endings). Consulted only when a name has no
        //    entry of its own, so an exact name always wins.
        //    The longest ending is tried first, so when several match ("name" and "accountName") the most specific
        //    one wins whatever order the configuration lists them in.
        List<Map.Entry<String, String>> endings =
                new ArrayList<Map.Entry<String, String>>(loggingProps.getFieldEndings().entrySet());
        for (Map.Entry<String, String> entry : endings) {
            MaskingStrategySpec.parse(entry.getValue());  // an invalid spec fails startup, as for field-strategies
        }
        Collections.sort(endings, new Comparator<Map.Entry<String, String>>() {
            @Override
            public int compare(Map.Entry<String, String> a, Map.Entry<String, String> b) {
                return normalizeFieldName(b.getKey()).length() - normalizeFieldName(a.getKey()).length();
            }
        });
        for (Map.Entry<String, String> entry : endings) {
            String ending = normalizeFieldName(entry.getKey());
            if (ending != null && !ending.isEmpty()) {
                fieldEndings.put(ending, MaskingStrategySpec.parse(entry.getValue()));
            }
        }

        // Name endings that catch the spellings no list anticipates (auth_token, clientSecret).
        for (String suffix : loggingProps.getMaskedFieldSuffixes()) {
            String normalized = normalizeFieldName(suffix);
            if (normalized != null && !normalized.isEmpty()) {
                sensitiveSuffixes.add(normalized);
            }
        }

        // Register custom regex patterns
        for (SigNozLoggingProperties.PatternConfig pc : loggingProps.getCustomPatterns()) {
            if (pc.getRegex() != null && !pc.getRegex().isEmpty()) {
                messagePatterns.add(RegexMaskingStrategy.fullMatch(pc.getRegex()));
            }
        }

        // Built-in message-level patterns (applied to free-form log text)
        messagePatterns.add(new RegexMaskingStrategy(
                "(?i)(password|passwd|pwd)\\s*[=:\\s]+\\s*(\\[[^\\]\\r\\n]*\\]|\\S+)",
                "$1=***"));
        messagePatterns.add(new RegexMaskingStrategy(
                "(?i)(bearer\\s+)[A-Za-z0-9._\\-]{8,}",
                "$1***"));
        // Card numbers. The previous pattern was a fixed 4-4-4-4 group and so only ever matched
        // 16-digit PANs; 19-digit PANs (Verve, UnionPay, some Maestro) passed straight through.
        // ISO/IEC 7812 allows 13-19 digits, so match that range, anchored on a plausible major
        // industry identifier (3-6) to avoid swallowing epoch timestamps and numeric ids, which
        // start with 1 at present-day values.
        messagePatterns.add(new RegexMaskingStrategy(
                "\\b[3-6](?:[ -]?\\d){12,18}\\b",
                "[card-number-redacted]"));
        messagePatterns.add(new RegexMaskingStrategy(
                "\\b\\d{3}-\\d{2}-\\d{4}\\b",
                "***-**-****"));
    }

    /**
     * Returns the masked value for a given field name and raw value.
     * If the field is not registered for masking, the raw value is returned unchanged.
     *
     * @param fieldName case-insensitive field name
     * @param rawValue  value to potentially mask
     * @return masked value, or {@code rawValue} if not a sensitive field
     */
    public String mask(String fieldName, String rawValue) {
        if (!maskEnabled || fieldName == null) {
            return rawValue;
        }
        MaskingStrategy strategy = strategyFor(fieldName);
        if (strategy != null) {
            // Delegate to strategy even for null values so e.g. FullMaskingStrategy returns "***"
            return strategy.mask(fieldName, rawValue);
        }
        return rawValue;
    }

    /**
     * Applies all registered message-level regex patterns to a free-form log message.
     *
     * @param message the raw log message
     * @return the message with sensitive patterns replaced
     */
    public String maskMessage(String message) {
        if (!maskEnabled || message == null || message.isEmpty()) {
            return message;
        }
        String result = message;
        for (RegexMaskingStrategy strategy : messagePatterns) {
            // Use strategy.mask() so the strategy's own replacement template (e.g. "$1***") is applied
            result = strategy.mask(null, result);
        }
        return result;
    }

    /**
     * Whether the given field name should be masked.
     */
    public boolean isSensitiveField(String fieldName) {
        return maskEnabled && fieldName != null && strategyFor(fieldName) != null;
    }

    /**
     * Registers a custom strategy for a specific field name at runtime.
     */
    public void register(String fieldName, MaskingStrategy strategy) {
        if (fieldName != null && strategy != null) {
            putField(fieldName, strategy);
        }
    }

    /**
     * The form in which field names are compared: lower case, without {@code _}, {@code -} or
     * {@code .}. These separators are how the same name is spelled across JSON, headers, query
     * parameters and Java fields ({@code access_token}, {@code access-token}, {@code accessToken}),
     * so a name listed once matches all of them.
     *
     * @param fieldName a field name; may be {@code null}
     * @return the normalised name, or {@code null} for {@code null}
     */
    public static String normalizeFieldName(String fieldName) {
        if (fieldName == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(fieldName.length());
        for (int i = 0; i < fieldName.length(); i++) {
            char c = fieldName.charAt(i);
            if (c != '_' && c != '-' && c != '.') {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private void putField(String fieldName, MaskingStrategy strategy) {
        String normalized = normalizeFieldName(fieldName);
        if (normalized != null && !normalized.isEmpty()) {
            fieldStrategies.put(normalized, strategy);
        }
    }

    /** The strategy for a field: its own entry if it has one, else full masking on a suffix match. */
    private MaskingStrategy strategyFor(String fieldName) {
        String normalized = normalizeFieldName(fieldName);
        if (normalized == null || normalized.isEmpty()) {
            return null;
        }
        MaskingStrategy strategy = fieldStrategies.get(normalized);
        if (strategy != null) {
            return strategy;
        }
        for (Map.Entry<String, MaskingStrategy> suffix : fieldEndings.entrySet()) {
            if (normalized.endsWith(suffix.getKey())) {
                return suffix.getValue();
            }
        }
        for (String suffix : sensitiveSuffixes) {
            if (normalized.endsWith(suffix)) {
                return SUFFIX_MATCH_STRATEGY;
            }
        }
        return null;
    }

    /**
     * Masks sensitive parameters in a raw URL query string, leaving the others as they arrived.
     *
     * <p>The query is split into parameters rather than matched with {@link #maskJsonString}'s
     * {@code field=value} pattern, which ends a value at characters such as {@code ,} and
     * {@code ;}. Those are legal unencoded in a query, so the tail of a secret would be logged.
     * Names are percent-decoded for the lookup; values reach the strategy still encoded, so a
     * strategy that keeps part of a value cannot write a decoded line break into the log.
     *
     * <p>A non-sensitive parameter can still carry a secret in encoded form: an OAuth
     * {@code redirect_uri=https%3A%2F%2Fapp%2Fcb%3Faccess_token%3D...} holds a URL whose own query
     * has a token, and no pattern matches the encoded text. Such a value is decoded and its content
     * masked (see {@link #maskEncodedValue}); only when that changes something is the parameter
     * rewritten, so ordinary queries are logged exactly as they arrived.
     *
     * @param rawQuery the raw query string, without the leading {@code ?}
     * @return the query string with sensitive parameter values masked
     */
    public String maskQueryString(String rawQuery) {
        return maskQueryString(rawQuery, 0);
    }

    /** How many levels of percent-encoded nesting are decoded before a value is left as it is. */
    private static final int MAX_QUERY_NESTING = 3;

    private String maskQueryString(String rawQuery, int depth) {
        if (!maskEnabled || rawQuery == null || rawQuery.isEmpty()) {
            return rawQuery;
        }
        String[] parameters = rawQuery.split("&", -1);
        StringBuilder masked = new StringBuilder(rawQuery.length());
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                masked.append('&');
            }
            masked.append(maskQueryParameter(parameters[i], depth));
        }
        return masked.toString();
    }

    private String maskQueryParameter(String parameter, int depth) {
        int separator = parameter.indexOf('=');
        if (separator >= 0) {
            String rawName = parameter.substring(0, separator);
            String name = decodeQueryName(rawName);
            String rawValue = parameter.substring(separator + 1);
            if (isSensitiveField(name)) {
                return rawName + '=' + mask(name, rawValue);
            }
            String maskedValue = maskEncodedValue(rawValue, depth);
            if (maskedValue != null) {
                return rawName + '=' + maskedValue;
            }
        }
        // Not a sensitive name, but the value can still hold a card number or a
        // semicolon-separated pair, so the payload patterns apply.
        return maskJsonString(parameter);
    }

    /**
     * Masks what a percent-encoded query value carries once decoded.
     *
     * <p>The decoded value is masked as a URL when it holds a {@code ?} (its own query masked
     * parameter by parameter, so a nested secret is masked whole) and otherwise as a query-shaped or
     * free-text payload, which covers an encoded form body and a card number written as
     * {@code 4111+1111+...}. Decoding repeats for each nested level up to
     * {@value #MAX_QUERY_NESTING}, so double-encoded values are covered too.
     *
     * @return the masked value, re-encoded, or {@code null} when the value is not encoded, cannot
     *         be decoded, or holds nothing to mask; the caller then keeps the original text
     */
    private String maskEncodedValue(String rawValue, int depth) {
        if (depth >= MAX_QUERY_NESTING || (rawValue.indexOf('%') < 0 && rawValue.indexOf('+') < 0)) {
            return null;
        }
        String decoded;
        try {
            decoded = URLDecoder.decode(rawValue, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
        String masked;
        int query = decoded.indexOf('?');
        if (query >= 0) {
            masked = maskJsonString(decoded.substring(0, query)) + '?'
                    + maskQueryString(decoded.substring(query + 1), depth + 1);
        } else {
            masked = maskQueryString(decoded, depth + 1);
        }
        if (masked.equals(decoded)) {
            return null;
        }
        try {
            // Re-encoded rather than logged decoded: the decoded text could hold a line break.
            return URLEncoder.encode(masked, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return null;
        }
    }

    private static String decodeQueryName(String rawName) {
        try {
            return URLDecoder.decode(rawName, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            // A malformed escape cannot be decoded; compare the name as it arrived.
            return rawName;
        }
    }

    /**
     * Masks sensitive values in a rendered log payload.
     *
     * <p>Despite the name this is not JSON-only. It applies, in order: the message-level regex
     * patterns, then {@code "field":"value"} JSON pairs, then bare {@code field=value} pairs. The
     * last covers {@code application/x-www-form-urlencoded} bodies and Lombok's default
     * {@code toString} rendering, both of which are common ways a secret reaches a log line without
     * ever looking like JSON.
     */
    public String maskJsonString(String json) {
        if (!maskEnabled || json == null || json.isEmpty()) {
            return json;
        }
        // XML is parsed rather than pattern-matched: element text can be split across nodes and
        // namespace prefixes separate the field name from its value, so a regex over the serialised
        // form misses fields it appears to cover.
        if (XmlMasker.looksLikeXml(json)) {
            return XmlMasker.mask(json, this);
        }
        // By field name first, so each field gets its own strategy. The free-text patterns below
        // would otherwise rewrite a value before its field is seen: a PAN under "cardPan" became
        // "[card-number-redacted]", and the pci profile's partial mask (keep BIN and last four)
        // was then applied to that placeholder. Once a field is masked its value no longer
        // matches the patterns, so running them second changes nothing a field rule decided.
        //
        // Both passes find every name/value pair and look the name up, rather than searching for
        // each registered name: names are normalised and suffix-matched, so the set of sensitive
        // names is open-ended. One pass per shape is also cheaper than one per registered field.
        // Escaped JSON first: a payload logged as a JSON string, or stored in a string field of
        // another document, reads \"fieldName\":\"value\" (or deeper), which the plain pass
        // below cannot see. Its values are rescanned, so a pair nested in a non-sensitive escaped
        // value ({\"body\":\"{\\\"tmk\\\":...}\"}) is still found.
        String result = maskPairs(ESCAPED_JSON_PAIR, json, true);

        // Arrays under a sensitive name ("recipients":["a@x","b@x"]), plain or escaped: each element is masked with
        // the field's strategy. The pair passes only see a quoted value, so the elements were logged as they were.
        result = maskArrays(result);

        // "fieldName":"value" or "fieldName": "value"
        result = maskPairs(JSON_PAIR, result, false);

        // Then the `field=value` form. This covers two shapes JSON matching misses entirely:
        // application/x-www-form-urlencoded bodies (the conventional OAuth2 token request) and
        // Lombok's default toString rendering, which is what a DTO logged with {} produces.
        // Values are rescanned: in Request(customer=Customer(email=x, ...)) the non-sensitive outer pair
        // would otherwise swallow the first inner one.
        result = maskPairs(KV_PAIR, result, true);

        // Then the free-text patterns, for secrets that are not under a sensitive name.
        return maskMessage(result);
    }

    /**
     * Replaces the value of every pair whose name is sensitive. Every pattern has the named groups
     * {@code name} and {@code value}; the text around them is copied unchanged.
     *
     * @param rescanValues whether the value of a non-sensitive pair is searched for further pairs.
     *                     Needed for escaped JSON, whose values can hold more deeply escaped JSON.
     */
    private String maskPairs(Pattern pattern, String input, boolean rescanValues) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = null;
        int copied = 0;
        int from = 0;
        while (from <= input.length() && m.find(from)) {
            String name = m.group("name");
            MaskingStrategy strategy = strategyFor(name);
            if (strategy == null) {
                from = rescanValues ? m.start("value") : m.end();
                if (from == m.start() && from == m.end()) {
                    from++;
                }
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(input.length());
            }
            int valueEnd = pattern == KV_PAIR
                    ? multiWordValueEnd(input, name, m.start("name"), m.start("value"), m.end("value"))
                    : m.end("value");
            sb.append(input, copied, m.start("value"))
                    .append(strategy.mask(name, input.substring(m.start("value"), valueEnd)));
            copied = valueEnd;
            from = Math.max(m.end(), valueEnd);
        }
        if (sb == null) {
            return input;
        }
        return sb.append(input, copied, input.length()).toString();
    }

    /**
     * Masks every string or number element of a JSON array whose field name is sensitive, at any escape depth. The
     * array runs to its first {@code ]}; elements keep their quoting (a number becomes a quoted masked string), so
     * the surrounding JSON keeps its shape.
     */
    private String maskArrays(String input) {
        Matcher m = JSON_ARRAY_START.matcher(input);
        StringBuilder sb = null;
        int copied = 0;
        int from = 0;
        while (m.find(from)) {
            String name = m.group("name");
            MaskingStrategy strategy = strategyFor(name);
            int arrayStart = m.end();
            int arrayEnd = input.indexOf(']', arrayStart);
            if (strategy == null || arrayEnd < 0) {
                from = arrayStart;
                continue;
            }
            String esc = m.group("esc");
            if (sb == null) {
                sb = new StringBuilder(input.length());
            }
            sb.append(input, copied, arrayStart)
                    .append(maskArrayElements(input.substring(arrayStart, arrayEnd), esc, name, strategy));
            copied = arrayEnd;
            from = arrayEnd;
        }
        if (sb == null) {
            return input;
        }
        return sb.append(input, copied, input.length()).toString();
    }

    private static String maskArrayElements(String elements, String esc, String name, MaskingStrategy strategy) {
        String quote = Pattern.quote(esc + "\"");
        Pattern element = Pattern.compile(quote + "(.*?)(?<!\\\\)" + quote + "|(?<![\\w.*])-?\\d+(?:\\.\\d+)?(?![\\w.*])");
        Matcher m = element.matcher(elements);
        StringBuilder sb = new StringBuilder(elements.length());
        int copied = 0;
        while (m.find()) {
            String value = m.group(1) != null ? m.group(1) : m.group();
            sb.append(elements, copied, m.start()).append(esc).append('"').append(strategy.mask(name, value))
                    .append(esc).append('"');
            copied = m.end();
        }
        return sb.append(elements, copied, elements.length()).toString();
    }

    /** The opening of {@code "name":[}, with the same escape depth before every quote. */
    private static final Pattern JSON_ARRAY_START = Pattern.compile(
            "(?<esc>\\\\*)\"(?<name>[^\"\\\\\\r\\n]{1,128})\\k<esc>\"\\s*:\\s*\\[");

    /**
     * Where the value of a sensitive {@code name=value} pair really ends. The pattern stops a value at
     * the first space, which is right for form bodies and query strings but not for Lombok's
     * {@code toString}, where {@code Payer(cardholder=ADA LOVELACE, terminalId=...)} would log
     * {@code LOVELACE}. Inside such a structure (the pair follows {@code (}, <code>{</code>, {@code [} or a
     * comma) the value runs on, across spaces and commas, until a character that cannot be part of it
     * ({@code ; ) } ] " ' \ &} or a line break) or a comma that starts the next {@code name=} field.
     * In free text the same holds for names and addresses (a field whose name ends in {@code name},
     * {@code holder} or {@code address}); any other value, such as a secret in
     * {@code login with password=x done}, still ends at the space.
     */
    private static int multiWordValueEnd(String input, String name, int nameStart, int valueStart, int valueEnd) {
        if (valueEnd > valueStart && input.charAt(valueStart) == '[') {
            return valueEnd;  // a list, already matched to its closing bracket
        }
        int before = nameStart - 1;
        while (before >= 0 && input.charAt(before) == ' ') {
            before--;
        }
        boolean structure = before >= 0 && "({[,".indexOf(input.charAt(before)) >= 0;
        if (!structure && !isMultiWordName(name)) {
            return valueEnd;  // free text, and not a name or an address
        }
        int end = valueEnd;
        while (end < input.length()) {
            char c = input.charAt(end);
            if (VALUE_TERMINATORS.indexOf(c) >= 0) {
                break;
            }
            if (c == ',' && NEXT_FIELD.matcher(input).region(end, input.length()).lookingAt()) {
                break;
            }
            end++;
        }
        // Trailing spaces before the terminator are not part of the value.
        while (end > valueEnd && Character.isWhitespace(input.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    /** Fields whose values naturally hold spaces: personal and business names, cardholder, addresses. */
    private static boolean isMultiWordName(String name) {
        String normalized = normalizeFieldName(name);
        return normalized.endsWith("name") || normalized.endsWith("holder") || normalized.endsWith("address");
    }

    private static final String VALUE_TERMINATORS = ";)}]\"'\\&\r\n";

    /** A comma followed by the next {@code name=} of a Lombok {@code toString} or a key/value list. */
    private static final Pattern NEXT_FIELD = Pattern.compile(",\\s*[A-Za-z0-9_][\\w.-]{0,127}\\s*=");

    /**
     * {@code \"name\":\"value\"}, at any escape depth: the run of backslashes before the opening
     * quote is captured and must repeat before every quote of the pair. The value ends at a quote
     * preceded by exactly that run, so an escaped quote inside the value (preceded by more
     * backslashes) does not end it early.
     */
    private static final Pattern ESCAPED_JSON_PAIR = Pattern.compile(
            "(?<esc>\\\\+)\"(?<name>[^\"\\\\\\r\\n]{1,128})\\k<esc>\"\\s*:\\s*\\k<esc>\""
                    + "(?<value>.*?)(?<!\\\\)\\k<esc>\"");

    /**
     * {@code "name":"value"}. The name is any run of up to 128 characters without a quote,
     * backslash or line break; the value runs to the next quote, as before.
     */
    private static final Pattern JSON_PAIR = Pattern.compile(
            "\"(?<name>[^\"\\\\\\r\\n]{1,128})\"\\s*:\\s*\"(?<value>.*?)\"");

    /**
     * {@code name=value} where the name stands alone.
     *
     * <p>The leading {@code (?<![\w.-])} and the greedy name make the whole token the name, so
     * {@code pan} is never found inside {@code cardPan=}, which would mask from the wrong offset and
     * leave the first characters of the real value exposed. The value runs to the first separator
     * that can legitimately end one in a form body, a query string or a Lombok {@code toString}. A
     * value that opens with {@code [} runs to the matching {@code ]} instead: that is how a list or
     * array renders ({@code tokens=[a, b]}), and stopping at the first comma would mask only the
     * first element.
     */
    private static final Pattern KV_PAIR = Pattern.compile(
            "(?<![\\w.-])(?<name>\\w[\\w.-]{0,127})\\s*=\\s*(?<value>\\[[^\\]\\r\\n]*\\]|[^&\\s,;)\"'}\\]]*)");
}
