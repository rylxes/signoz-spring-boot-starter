package io.signoz.springboot.jpos;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.signoz.springboot.logging.SigNozJsonEncoder;
import io.signoz.springboot.masking.MaskingRegistry;
import io.signoz.springboot.properties.SigNozLoggingProperties;
import org.jpos.core.SimpleConfiguration;
import org.jpos.iso.ISOBinaryField;
import org.jpos.iso.ISOException;
import org.jpos.iso.ISOMsg;
import org.jpos.iso.packager.ISO87BPackager;
import org.jpos.util.LogEvent;
import org.jpos.util.Loggeable;
import org.jpos.util.SimpleLogSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SigNozJposLogListenerTest {

    private static final String CANARY = "s3cret";

    /** Built at runtime: a 16-digit PAN whose middle six digits must never be logged. */
    private static final String PAN_HEAD = "539983";
    private static final String PAN_MIDDLE = "774411";
    private static final String PAN_TAIL = "0001";
    private static final String PAN = PAN_HEAD + PAN_MIDDLE + PAN_TAIL;

    private ListAppender<ILoggingEvent> appender;
    private Logger jposLogger;
    private org.jpos.util.Logger jpos;
    private SimpleLogSource source;

    @BeforeEach
    void setUp() {
        JposLogSettings.resetDefaults();
        jposLogger = (Logger) LoggerFactory.getLogger("SIGNOZ_JPOS");
        appender = new ListAppender<>();
        appender.start();
        jposLogger.addAppender(appender);
        jposLogger.setLevel(Level.INFO);
        jpos = new org.jpos.util.Logger();
        jpos.addListener(new SigNozJposLogListener());
        source = new SimpleLogSource(jpos, "channel/10.0.0.1:5000");
    }

    @AfterEach
    void tearDown() {
        jposLogger.detachAppender(appender);
        jposLogger.setLevel(null);
        JposLogSettings.resetDefaults();
        MDC.clear();
    }

    @Test
    void oneIsoMessageIsOneRecordWithTheSummaryAndMdcFields() throws ISOException {
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        assertThat(appender.list).hasSize(1);
        ILoggingEvent record = appender.list.get(0);
        String line = record.getFormattedMessage();
        assertThat(record.getLevel()).isEqualTo(Level.INFO);
        assertThat(line).doesNotContain("\n");
        assertThat(line).startsWith("ISO8583 send channel/10.0.0.1:5000 mti=0200 stan=000123 rrn=000000000042 tid=2FLW0001");
        assertThat(line).contains("3=000000", "4=000000001000");
        assertThat(record.getMDCPropertyMap())
                .containsEntry(SigNozJposLogListener.MDC_EVENT, "send")
                .containsEntry(SigNozJposLogListener.MDC_REALM, "channel/10.0.0.1:5000")
                .containsEntry(SigNozJposLogListener.MDC_MTI, "0200")
                .containsEntry(SigNozJposLogListener.MDC_STAN, "000123")
                .containsEntry(SigNozJposLogListener.MDC_RRN, "000000000042")
                .containsEntry(SigNozJposLogListener.MDC_TID, "2FLW0001");
    }

    @Test
    void theJsonConsoleLineIsOneLineWithTheIsoFieldsAsJsonFields() throws Exception {
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        SigNozJsonEncoder encoder = new SigNozJsonEncoder();
        encoder.setMaskingRegistry(new MaskingRegistry(new SigNozLoggingProperties()));
        encoder.setContext(new LoggerContext());
        encoder.start();
        String json = new String(encoder.encode(appender.list.get(0)), StandardCharsets.UTF_8).trim();

        // One physical line, and no XML line breaks escaped into it.
        assertThat(json).doesNotContain("\n").doesNotContain("\\n").doesNotContain(PAN_MIDDLE).doesNotContain(CANARY);
        JsonNode node = new ObjectMapper().readTree(json);
        assertThat(node.path("logger_name").asText()).isEqualTo("SIGNOZ_JPOS");
        assertThat(node.path("iso_rrn").asText()).isEqualTo("000000000042");
        assertThat(node.path("iso_tid").asText()).isEqualTo("2FLW0001");
        assertThat(node.path("iso_event").asText()).isEqualTo("send");
        assertThat(node.path("message").asText()).startsWith("ISO8583 send channel/10.0.0.1:5000 mti=0200");
    }

    @Test
    void cardDataPinBlockAndKeysAreMaskedByFieldNumber() throws ISOException {
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        String line = appender.list.get(0).getFormattedMessage();
        assertThat(line).contains("2=" + PAN_HEAD + "******" + PAN_TAIL);
        assertThat(line).doesNotContain(PAN_MIDDLE).doesNotContain(CANARY);
        assertThat(line).contains("14=[WIPED]", "52=[WIPED]", "53=[WIPED]", "55=[WIPED]");
        assertThat(line).contains("35=" + PAN_HEAD + "******" + PAN_TAIL + "D");
    }

    @Test
    void theMessageJposHoldsIsNotChanged() throws ISOException {
        ISOMsg msg = purchase();
        LogEvent ev = new LogEvent(source, "send", msg);
        org.jpos.util.Logger.log(ev);

        assertThat(ev.getPayLoad()).containsExactly(msg);
        assertThat(msg.getString(2)).isEqualTo(PAN);
        assertThat(msg.getString(52)).isEqualTo(CANARY + "52");
    }

    @Test
    void trackDataKeepsOnlyTheMaskedPanAndTheSeparator() {
        assertThat(IsoMessageMasker.protectDigits(PAN + "=" + "2512" + CANARY))
                .isEqualTo(PAN_HEAD + "******" + PAN_TAIL + "=**********");
        assertThat(IsoMessageMasker.protectDigits(PAN + "D2512101")).isEqualTo(PAN_HEAD + "******" + PAN_TAIL + "D*******");
        assertThat(IsoMessageMasker.protectDigits("123456789012")).isEqualTo("************");
    }

    @Test
    void postilionSubfieldIsWipedAndItsSiblingsKept() throws ISOException {
        ISOMsg msg = purchase();
        ISOMsg f127 = new ISOMsg(127);
        f127.set(2, "SWITCHKEY01");
        f127.set(25, "<IccData>" + CANARY + "</IccData>");
        msg.set(f127);

        org.jpos.util.Logger.log(new LogEvent(source, "send", msg));

        String line = appender.list.get(0).getFormattedMessage();
        assertThat(line).contains("127.2=SWITCHKEY01", "127.25=[WIPED]").doesNotContain(CANARY);
        assertThat(line.indexOf("4=")).isLessThan(line.indexOf("11=")).isLessThan(line.indexOf("127.2="));
    }

    @Test
    void aSubfieldPathThroughAPlainFieldWipesTheWholeField() throws ISOException {
        ISOMsg msg = purchase();
        msg.set(127, "flat " + CANARY);

        org.jpos.util.Logger.log(new LogEvent(source, "send", msg));

        assertThat(appender.list.get(0).getFormattedMessage()).contains("127=[WIPED]").doesNotContain(CANARY);
    }

    @Test
    void binaryFieldsAreWipedEvenWhenListedToProtect() throws ISOException {
        ISOMsg msg = purchase();
        msg.set(new ISOBinaryField(2, PAN.getBytes()));
        msg.set(new ISOBinaryField(64, new byte[]{0x0A, 0x0B}));

        org.jpos.util.Logger.log(new LogEvent(source, "send", msg));

        String line = appender.list.get(0).getFormattedMessage();
        assertThat(line).contains("2=[WIPED]", "64=0A0B").doesNotContain(PAN_MIDDLE);
    }

    @Test
    void wipedFieldsReadWipedWhenTheMessageHasABinaryPackager() throws ISOException {
        // A channel attaches its packager before it logs. With a binary field packager, jPOS hex-decodes a
        // string set on that field, so "[WIPED]" used to come out as junk bytes such as FFFFFEFF.
        ISOMsg msg = purchase();
        ISO87BPackager packager = new ISO87BPackager();
        msg.setPackager(packager);
        msg.set(52, (CANARY + "52").getBytes(StandardCharsets.US_ASCII));

        org.jpos.util.Logger.log(new LogEvent(source, "send", msg));

        String line = appender.list.get(0).getFormattedMessage();
        assertThat(line).contains("52=[WIPED]", "53=[WIPED]", "55=[WIPED]", "14=[WIPED]");
        assertThat(line).doesNotContain(CANARY).doesNotContain(PAN_MIDDLE);
        assertThat(msg.getPackager()).isSameAs(packager);
    }

    @Test
    void exceptionsAndErrorTagsRaiseTheLevel() {
        org.jpos.util.Logger.log(new LogEvent(source, "receive", new java.io.EOFException("peer closed")));
        org.jpos.util.Logger.log(new LogEvent(source, "error", "unable to connect"));

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(appender.list.get(0).getThrowableProxy().getClassName()).isEqualTo("java.io.EOFException");
        assertThat(appender.list.get(0).getFormattedMessage()).contains("java.io.EOFException: peer closed");
        assertThat(appender.list.get(1).getLevel()).isEqualTo(Level.ERROR);
        assertThat(appender.list.get(1).getFormattedMessage()).isEqualTo("ISO8583 error channel/10.0.0.1:5000 | unable to connect");
    }

    @Test
    void otherPayloadsAreLeftOutUnlessAskedFor() {
        Loggeable context = (p, indent) -> p.println("<context>\n  <pan>" + CANARY + "</pan>\n</context>");
        org.jpos.util.Logger.log(new LogEvent(source, "commit", context));
        assertThat(appender.list.get(0).getFormattedMessage()).doesNotContain(CANARY).contains("<" + context.getClass().getName() + ">");

        JposLogSettings.setDefaults(new JposLogSettings("SIGNOZ_JPOS", JposLogSettings.builtIn().getProtect(),
                JposLogSettings.builtIn().getWipe(), true, true));
        org.jpos.util.Logger.log(new LogEvent(source, "commit", context));
        assertThat(appender.list.get(1).getFormattedMessage())
                .isEqualTo("ISO8583 commit channel/10.0.0.1:5000 | <context> <pan>" + CANARY + "</pan> </context>");
    }

    @Test
    void maskedXmlIsOneRecordAtDebugOnly() throws ISOException {
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));
        assertThat(appender.list).hasSize(1);

        jposLogger.setLevel(Level.DEBUG);
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        assertThat(appender.list).hasSize(3);
        ILoggingEvent xml = appender.list.get(2);
        assertThat(xml.getLevel()).isEqualTo(Level.DEBUG);
        assertThat(xml.getFormattedMessage()).startsWith("ISO8583 send xml <isomsg").doesNotContain("\n")
                .doesNotContain(PAN_MIDDLE).doesNotContain(CANARY).contains("[WIPED]");
    }

    @Test
    void mdcIsRestoredAfterTheRecord() throws ISOException {
        MDC.put(SigNozJposLogListener.MDC_RRN, "outer");
        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        assertThat(MDC.get(SigNozJposLogListener.MDC_RRN)).isEqualTo("outer");
        assertThat(MDC.get(SigNozJposLogListener.MDC_MTI)).isNull();
    }

    @Test
    void aPayloadThatCannotBeRenderedNeverReachesJposOrTheLog() {
        JposLogSettings.setDefaults(new JposLogSettings("SIGNOZ_JPOS", Collections.<String>emptyList(),
                Collections.<String>emptyList(), true, true));
        Loggeable broken = (p, indent) -> {
            throw new IllegalStateException(CANARY);
        };
        LogEvent ev = new LogEvent(source, "commit", broken);

        assertThat(new SigNozJposLogListener().log(ev)).isSameAs(ev);
        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(appender.list.get(0).getFormattedMessage()).doesNotContain(CANARY)
                .contains("could not render a jPOS commit event", "java.lang.IllegalStateException");
    }

    @Test
    void publishedDefaultsApplyToListenersWithoutTheirOwn() throws ISOException {
        JposLogSettings.setDefaults(JposLogSettings.builtIn().withFields(
                Collections.<String>emptyList(), Arrays.asList("2", "4")));

        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        assertThat(appender.list.get(0).getFormattedMessage()).contains("2=[WIPED]", "4=[WIPED]");
    }

    @Test
    void jposXmlPropertiesOverrideThePublishedLists() throws ISOException {
        Properties props = new Properties();
        props.setProperty("protect", "2");
        props.setProperty("wipe", "4 52");
        SigNozJposLogListener listener = new SigNozJposLogListener();
        listener.setConfiguration(new SimpleConfiguration(props));
        jpos.removeAllListeners();
        jpos.addListener(listener);

        org.jpos.util.Logger.log(new LogEvent(source, "send", purchase()));

        String line = appender.list.get(0).getFormattedMessage();
        assertThat(line).contains("4=[WIPED]", "52=[WIPED]", "2=" + PAN_HEAD + "******" + PAN_TAIL);
        // Only the listed fields: 53 is no longer wiped by this listener.
        assertThat(line).contains("53=" + CANARY + "53");
    }

    @Test
    void badMaskingConfigurationIsRejected() {
        Properties props = new Properties();
        props.setProperty("wipe", "52 pinblock");
        assertThatThrownBy(() -> new SigNozJposLogListener().setConfiguration(new SimpleConfiguration(props)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("pinblock");

        assertThatThrownBy(() -> JposLogSettings.builtIn().withFields(Arrays.asList("2"), Arrays.asList("2")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("both");
        assertThatThrownBy(() -> new JposLogSettings(" ", Collections.<String>emptyList(),
                Collections.<String>emptyList(), false, true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fieldListsParseLikeProtectedLogListener() {
        assertThat(JposLogSettings.parseFieldList(" 2 35,45  127.25 ")).containsExactly("2", "35", "45", "127.25");
        assertThat(JposLogSettings.parseFieldList(null)).isEmpty();
    }

    private static ISOMsg purchase() throws ISOException {
        ISOMsg msg = new ISOMsg("0200");
        msg.set(2, PAN);
        msg.set(3, "000000");
        msg.set(4, "000000001000");
        msg.set(11, "000123");
        msg.set(14, "2512");
        msg.set(35, PAN + "D2512101" + "1234");
        msg.set(37, "000000000042");
        msg.set(41, "2FLW0001");
        msg.set(52, CANARY + "52");
        msg.set(53, CANARY + "53");
        msg.set(55, CANARY + "55");
        return msg;
    }
}
