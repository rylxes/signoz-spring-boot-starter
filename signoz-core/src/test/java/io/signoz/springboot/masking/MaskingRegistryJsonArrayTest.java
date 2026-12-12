package io.signoz.springboot.masking;

import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A sensitive field whose value is a JSON array, in JSON logged inside a message: {@code {"recipients":["a@x","b@x"]}}.
 * The {@code "name":"value"} pass only matched a quoted value, so every element was logged.
 */
class MaskingRegistryJsonArrayTest {

    /** Value planted in a sensitive position; it must never appear in masked output. */
    private static final String CANARY = "s3cret";

    private static MaskingRegistry registry() {
        SigNozLoggingProperties props = new SigNozLoggingProperties();
        props.setProfiles(Arrays.asList("pii"));
        props.setCustomPatterns(Collections.emptyList());
        props.setFieldStrategies(Collections.singletonMap("recipients", "full"));
        return new MaskingRegistry(props);
    }

    @Test
    @DisplayName("every element of an array under a sensitive name is masked, and the JSON keeps its shape")
    void arrayElementsAreMasked() {
        String masked = registry().maskJsonString(
                "{\"subject\":\"Hi\",\"recipients\":[\"" + CANARY + "@x.test\", \"ada@" + CANARY + ".test\"],\"n\":1}");
        assertThat(masked).doesNotContain(CANARY)
                .isEqualTo("{\"subject\":\"Hi\",\"recipients\":[\"***\", \"***\"],\"n\":1}");
    }

    @Test
    @DisplayName("numbers in the array are masked with the field's strategy too")
    void numbersInTheArrayAreMasked() {
        String masked = registry().maskJsonString("{\"accountNumber\":[1234567890, \"0123456789\"]}");
        assertThat(masked).doesNotContain("1234567890").doesNotContain("0123456789")
                .contains("******7890").contains("******6789");
    }

    @Test
    @DisplayName("an array inside escaped JSON is masked")
    void escapedArrayIsMasked() {
        String masked = registry().maskJsonString("payload \"{\\\"recipients\\\":[\\\"" + CANARY + "@x\\\"]}\"");
        assertThat(masked).doesNotContain(CANARY).contains("[\\\"***\\\"]");
    }

    @Test
    @DisplayName("arrays under other names are left exactly as they were")
    void otherArraysAreUnchanged() {
        String line = "{\"items\":[\"a\", \"b\"],\"ids\":[1, 2]}";
        assertThat(registry().maskJsonString(line)).isEqualTo(line);
    }
}
