package io.signoz.springboot.masking;

import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code signoz.logging.field-endings}: a strategy for every field whose name ends with a given ending, so a service
 * covers {@code senderEmail}, {@code invoicePayerEmail} and {@code linkingEmail} with one {@code email} entry.
 */
class FieldEndingsTest {

    /** Value planted in a sensitive position; it must never appear in masked output. */
    private static final String CANARY = "s3cret";

    private static MaskingRegistry registry(Map<String, String> endings, Map<String, String> fields) {
        SigNozLoggingProperties props = new SigNozLoggingProperties();
        props.setCustomPatterns(Collections.emptyList());
        props.setFieldEndings(endings);
        props.setFieldStrategies(fields);
        return new MaskingRegistry(props);
    }

    private static Map<String, String> map(String... keysAndValues) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            m.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return m;
    }

    @Test
    @DisplayName("an ending masks every field whose name ends with it, with its own strategy")
    void endingsApplyTheirStrategy() {
        MaskingRegistry r = registry(map("email", "full", "account_number", "partial:0:4"), map());

        assertThat(r.mask("senderEmail", CANARY)).isEqualTo("***");
        assertThat(r.mask("invoice_payer_email", CANARY)).isEqualTo("***");
        assertThat(r.mask("settlementAccountNumber", "0123456789")).isEqualTo("******6789");
        assertThat(r.maskJsonString("{\"linkingEmail\":\"" + CANARY + "\"}")).doesNotContain(CANARY);
    }

    @Test
    @DisplayName("names that only contain the ending, or end in something else, stay readable")
    void onlyTheEndingCounts() {
        MaskingRegistry r = registry(map("email", "full"), map());

        assertThat(r.isSensitiveField("emailVerified")).isFalse();
        assertThat(r.isSensitiveField("merchantName")).isFalse();
    }

    @Test
    @DisplayName("an exact field-strategies entry wins over an ending")
    void exactNameWins() {
        MaskingRegistry r = registry(map("accountnumber", "full"), map("crAccountNumber", "partial:0:4"));

        assertThat(r.mask("crAccountNumber", "0123456789")).isEqualTo("******6789");
        assertThat(r.mask("bankAccountNumber", "0123456789")).isEqualTo("***");
    }

    @Test
    @DisplayName("an invalid ending strategy stops startup instead of masking nothing")
    void invalidStrategyFailsFast() {
        assertThatThrownBy(() -> registry(map("email", "partial:x"), map()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("when several endings match, the longest one wins, whatever their order")
    void longestEndingWins() {
        MaskingRegistry nameFirst = registry(map("name", "full", "accountname", "partial:0:3"), map());
        MaskingRegistry nameLast = registry(map("accountname", "partial:0:3", "name", "full"), map());

        assertThat(nameFirst.mask("crAccountName", "ADA LOVELACE")).isEqualTo("*********ACE");
        assertThat(nameLast.mask("crAccountName", "ADA LOVELACE")).isEqualTo("*********ACE");
        assertThat(nameFirst.mask("merchantName", "ACME")).isEqualTo("***");
    }
}
