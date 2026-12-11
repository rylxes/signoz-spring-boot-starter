package io.signoz.springboot.masking;

import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Values with spaces in {@code name=value} text: Lombok's {@code toString} writes
 * {@code Payer(cardholder=ADA LOVELACE, terminalId=2FLW0001)}, and before 1.3.0 masking stopped at the
 * first space, so {@code LOVELACE} was logged. Services carried a "multi-word-names" regex for it.
 */
class MaskingRegistryMultiWordValueTest {

    /** Value planted in a sensitive position; it must never appear in masked output. */
    private static final String CANARY = "s3cret";

    private static MaskingRegistry registry() {
        SigNozLoggingProperties props = new SigNozLoggingProperties();
        props.setProfiles(Arrays.asList("pci", "pii"));
        props.setCustomPatterns(Collections.emptyList());
        return new MaskingRegistry(props);
    }

    @Test
    @DisplayName("a multi-word value in Lombok toString is masked whole and the next field survives")
    void lombokMultiWordValueIsMaskedWhole() {
        String masked = registry().maskJsonString(
                "Payer(cardHolderName=ADA " + CANARY + " LOVELACE, terminalId=2FLW0001, address=12 Marina Road, Lagos)");
        assertThat(masked).doesNotContain(CANARY).doesNotContain("LOVELACE").doesNotContain("Marina")
                .doesNotContain("Lagos").contains("terminalId=2FLW0001");
    }

    @Test
    @DisplayName("the last field before the closing parenthesis is masked up to it")
    void lastFieldIsMaskedUpToTheParenthesis() {
        String masked = registry().maskJsonString("Customer(id=7, firstName=ADA MARY " + CANARY + ")");
        assertThat(masked).doesNotContain(CANARY).contains("id=7").endsWith("***)");
    }

    @Test
    @DisplayName("a form body still ends a value at &")
    void formBodyStillEndsAtAmpersand() {
        String masked = registry().maskJsonString("grant_type=client_credentials&client_secret=" + CANARY + "&client_id=ada");
        assertThat(masked).doesNotContain(CANARY).contains("client_id=ada").contains("grant_type=client_credentials");
    }

    @Test
    @DisplayName("non-sensitive multi-word values are left alone")
    void nonSensitiveMultiWordValuesAreUnchanged() {
        String line = "Merchant(merchantName=FLW TEST STORE, terminalId=2FLW0001)";
        assertThat(registry().maskJsonString(line)).isEqualTo(line);
    }
}
