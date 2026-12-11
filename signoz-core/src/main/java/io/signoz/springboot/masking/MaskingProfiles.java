package io.signoz.springboot.masking;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Named, curated field → strategy sets, enabled with {@code signoz.logging.profiles}.
 *
 * <p>The flat {@code masked-fields} list makes every service rediscover the same domain knowledge:
 * which fields exist, and which of them may keep a readable remnant. A card processor that forgets
 * {@code cardHolderName}, or masks {@code cardPan} entirely and loses the BIN its support team needs,
 * has no way to tell from the config that anything is wrong. A profile encodes that policy once.
 *
 * <pre>
 * signoz:
 *   logging:
 *     profiles: [pci]
 * </pre>
 *
 * <p>Profiles are additive and applied in the order listed. They lose to explicit
 * {@code field-strategies} entries — see {@link MaskingRegistry}.
 */
public final class MaskingProfiles {

    /**
     * Payment-card fields, named as they appear on ISO-8583 derived DTOs.
     *
     * <p>PCI-DSS 3.2 forbids retaining Sensitive Authentication Data (PIN, PIN block, full track
     * data, chip/ICC data) after authorisation under any circumstance, so those are masked whole.
     * The PAN keeps its first six (BIN) and last four digits, which 3.3 permits and which is what
     * makes a log line usable for reconciliation.
     */
    public static final String PCI = "pci";

    /**
     * Personal data that is not card data: government identifiers, bank account numbers, contact
     * details and names.
     *
     * <p>Kept separate from {@link #PCI} because the two are driven by different obligations and
     * different services need different halves. A card processor wants both; a merchant-onboarding
     * service wants only this one. Profiles are additive, so {@code profiles: [pci, pii]} applies
     * each in turn.
     */
    public static final String PII = "pii";

    /**
     * Key material and card fields as ISO 8583 integrations name them: terminal and zone keys, the
     * field 53 key values and ZMK components, and the card fields by ISO number ({@code "35"}, and
     * {@code "field-35"} / {@code field35}), which is how ISO field maps and their JSON log.
     *
     * <p>Field 2 (PAN) keeps its BIN and last four, as in {@link #PCI}. Fields 14 (expiry), 35, 36 and
     * 45 (track data), 52 (PIN block), 53 (security control, key data) and 55 (ICC) are masked whole.
     * Opt-in rather than part of {@code pci}: bare numeric names would mask unrelated values in an
     * application that is not an ISO 8583 integration ({@code attempt 2=...}).
     */
    public static final String ISO8583 = "iso8583";

    private static final Map<String, Map<String, MaskingStrategy>> PROFILES;

    /** Name endings per profile: a field whose normalised name ends with one gets that strategy. */
    private static final Map<String, Map<String, MaskingStrategy>> SUFFIXES;

    static {
        Map<String, MaskingStrategy> pci = new LinkedHashMap<String, MaskingStrategy>();

        // PCI 3.3: BIN + last 4 may be retained.
        MaskingStrategy pan = new PartialMaskingStrategy(6, 4, '*');
        pci.put("cardpan", pan);
        pci.put("cardnumber", pan);
        pci.put("card_number", pan);
        pci.put("pan", pan);
        pci.put("primaryaccountnumber", pan);

        // PCI 3.2: Sensitive Authentication Data - never retainable in any form.
        MaskingStrategy full = new FullMaskingStrategy();
        pci.put("clearpin", full);
        pci.put("pinblock", full);
        pci.put("pin", full);
        pci.put("track2data", full);
        pci.put("track2", full);
        pci.put("iccdata", full);
        pci.put("cardexpirydate", full);
        pci.put("expirydate", full);
        pci.put("expiry", full);
        pci.put("cardexpiry", full);
        pci.put("carddata", full);
        pci.put("cvv", full);
        pci.put("cvv2", full);
        pci.put("cardpinenc", full);

        // Cardholder data.
        pci.put("cardholdername", full);
        pci.put("cardholder", full);

        // Credentials and secrets that travel with card traffic.
        pci.put("secretkey", full);
        pci.put("clientsecret", full);
        pci.put("apikeyvalue", full);
        pci.put("apikey", full);
        pci.put("token", full);
        pci.put("otp", full);

        Map<String, MaskingStrategy> pii = new LinkedHashMap<String, MaskingStrategy>();

        // Government and financial identifiers.
        pii.put("bvn", full);
        pii.put("nin", full);
        pii.put("ssn", full);
        pii.put("taxid", full);
        pii.put("passportnumber", full);

        // Bank account numbers keep the last four, which is what reconciliation and support need
        // and what customers are used to seeing.
        MaskingStrategy accountNumber = new PartialMaskingStrategy(0, 4, '*');
        pii.put("accountnumber", accountNumber);
        pii.put("account_number", accountNumber);
        pii.put("originatoraccountnumber", accountNumber);
        pii.put("destinationaccountnumber", accountNumber);
        pii.put("senderaccountnumber", accountNumber);

        // Contact details and names.
        for (String field : new String[]{
                "email", "emailaddress", "merchantemail",
                "phone", "phonenumber", "msisdn", "merchantphone",
                "customeremail", "customerphone", "customerphonenumber", "mobileno", "mobilenumber",
                "address", "merchantaddress", "residentialaddress",
                "dateofbirth", "dob",
                "accountname", "customername", "firstname", "lastname", "originatorname",
                "sendername", "payername", "recipientname", "fullname"}) {
            pii.put(field, full);
        }

        Map<String, MaskingStrategy> iso8583 = new LinkedHashMap<String, MaskingStrategy>();

        // Terminal and zone keys, their field 53 values, ZMK components and key-exchange values.
        for (String field : new String[]{
                "tmk", "tpk", "tsk", "zmk", "sessionkey", "compkey1", "compkey2",
                "field53tmk", "field53tsk", "field53tpk",
                "decryptedtmk", "keyunderparent", "parentkey"}) {
            iso8583.put(field, full);
        }

        // Card fields by ISO number. Names are normalised without '-', so "field2" also covers
        // "field-2" and "field_2".
        iso8583.put("2", pan);
        iso8583.put("field2", pan);
        for (String number : new String[]{"14", "35", "36", "45", "52", "53", "55"}) {
            iso8583.put(number, full);
            iso8583.put("field" + number, full);
        }

        // Endings, for the spellings no list anticipates (senderEmail, invoicePayerPhoneNo, crAccountName,
        // settlementAccountNumber). Exact names above, field-strategies and masked-fields win over these.
        Map<String, MaskingStrategy> piiSuffixes = new LinkedHashMap<String, MaskingStrategy>();
        for (String ending : new String[]{"email", "phone", "phoneno", "phonenum", "phonenumber", "accountname"}) {
            piiSuffixes.put(ending, full);
        }
        piiSuffixes.put("accountnumber", accountNumber);
        Map<String, Map<String, MaskingStrategy>> suffixes = new LinkedHashMap<String, Map<String, MaskingStrategy>>();
        suffixes.put(PII, Collections.unmodifiableMap(piiSuffixes));
        SUFFIXES = Collections.unmodifiableMap(suffixes);

        Map<String, Map<String, MaskingStrategy>> all =
                new LinkedHashMap<String, Map<String, MaskingStrategy>>();
        all.put(PCI, Collections.unmodifiableMap(pci));
        all.put(PII, Collections.unmodifiableMap(pii));
        all.put(ISO8583, Collections.unmodifiableMap(iso8583));
        PROFILES = Collections.unmodifiableMap(all);
    }

    private MaskingProfiles() {
        // utility
    }

    /**
     * @throws IllegalArgumentException for an unknown profile name. A silently ignored profile would
     *         read as "masking configured" while masking nothing.
     */
    public static Map<String, MaskingStrategy> get(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Profile name must not be null");
        }
        Map<String, MaskingStrategy> profile = PROFILES.get(name.trim().toLowerCase());
        if (profile == null) {
            throw new IllegalArgumentException(
                    "Unknown masking profile '" + name + "'. Available: " + PROFILES.keySet());
        }
        return profile;
    }

    /**
     * The name endings a profile masks, with their strategies; empty for a profile without any.
     *
     * @throws IllegalArgumentException for an unknown profile name, as {@link #get(String)} does
     */
    public static Map<String, MaskingStrategy> suffixes(String name) {
        get(name);
        Map<String, MaskingStrategy> profile = SUFFIXES.get(name.trim().toLowerCase());
        return profile != null ? profile : Collections.<String, MaskingStrategy>emptyMap();
    }

    public static java.util.Set<String> available() {
        return PROFILES.keySet();
    }
}
