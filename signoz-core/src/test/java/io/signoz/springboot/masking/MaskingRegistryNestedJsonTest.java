package io.signoz.springboot.masking;

import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JSON that was escaped once or more before it reached the masker: a payload logged as a JSON
 * string ({@code "{\"pan\":\"...\"}"}) or stored in a string field of another JSON document
 * ({@code {"body":"{\"tmk\":\"...\"}"}}). The plain {@code "name":"value"} pass cannot see these
 * pairs, so before 1.3.0 every service needed its own escaped-JSON regex.
 */
class MaskingRegistryNestedJsonTest {

    /** Value planted in a sensitive position; it must never appear in masked output. */
    private static final String CANARY = "s3cret";

    private static final String PAN = "5061051234566567";

    private static MaskingRegistry registry(String... profiles) {
        SigNozLoggingProperties props = new SigNozLoggingProperties();
        props.setProfiles(java.util.Arrays.asList(profiles));
        props.setCustomPatterns(Collections.emptyList());
        return new MaskingRegistry(props);
    }

    /** {@code text} JSON-escaped {@code depth} times, as a serialiser nesting it would write it. */
    private static String escaped(String text, int depth) {
        String result = text;
        for (int i = 0; i < depth; i++) {
            result = result.replace("\\", "\\\\").replace("\"", "\\\"");
        }
        return result;
    }

    @Test
    @DisplayName("a sensitive pair is masked at escape depths 1, 2 and 3")
    void masksPairsAtEveryEscapeDepth() {
        MaskingRegistry r = registry();
        for (int depth = 1; depth <= 3; depth++) {
            String json = escaped("{\"user\":\"ada\",\"password\":\"" + CANARY + "\"}", depth);
            String masked = r.maskJsonString("payload \"" + json + "\"");
            assertThat(masked).as("depth " + depth).doesNotContain(CANARY).contains("ada");
            assertThat(masked).as("depth " + depth + " keeps its escaping")
                    .contains(escaped("\"password\":\"***\"", depth));
        }
    }

    @Test
    @DisplayName("JSON inside a string field of another JSON document is masked")
    void masksJsonNestedInAStringField() {
        String line = "{\"body\":\"" + escaped("{\"token\":\"" + CANARY + "\",\"n\":1}", 1) + "\"}";
        assertThat(registry().maskJsonString(line)).doesNotContain(CANARY).contains("\\\"n\\\":1");
    }

    @Test
    @DisplayName("a nested PAN gets its field's strategy: the pci profile keeps BIN and last four")
    void nestedPanKeepsItsFieldStrategy() {
        String masked = registry("pci").maskJsonString(escaped("{\"cardPan\":\"" + PAN + "\"}", 1));
        assertThat(masked).doesNotContain(PAN).contains("506105******6567");
    }

    @Test
    @DisplayName("a name matched only by its suffix is masked when nested")
    void nestedSuffixMatchIsMasked() {
        String masked = registry().maskJsonString(escaped("{\"hmacSecret\":\"" + CANARY + "\"}", 2));
        assertThat(masked).doesNotContain(CANARY);
    }

    @Test
    @DisplayName("an escaped quote inside the value does not end the value early")
    void escapedQuoteInsideTheValueIsMaskedWhole() {
        // The secret holds a quote, so at depth 1 it reads s3\\\"cret: the quote is preceded by three
        // backslashes, not the one that ends the value.
        String masked = registry().maskJsonString(escaped("{\"password\":\"s3\\\"cret\",\"user\":\"ada\"}", 1));
        assertThat(masked).doesNotContain("cret").contains("ada");
    }

    @Test
    @DisplayName("escaped JSON with no sensitive name is left exactly as it was")
    void nonSensitiveNestedJsonIsUnchanged() {
        String line = "{\"body\":\"" + escaped("{\"order\":\"42\",\"items\":\"a,b\"}", 1) + "\"}";
        assertThat(registry().maskJsonString(line)).isEqualTo(line);
    }
}
