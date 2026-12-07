package io.signoz.springboot.autoconfigure;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.opentelemetry.api.OpenTelemetry;
import io.signoz.springboot.jpos.JposLogSettings;
import io.signoz.springboot.jpos.JposLogSettingsPublisher;
import io.signoz.springboot.jpos.SigNozJposLogListener;
import org.jpos.iso.ISOMsg;
import org.jpos.util.LogEvent;
import org.jpos.util.SimpleLogSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link SigNozJposAutoConfiguration}: settings are validated and published to listeners
 * jPOS creates itself, and nothing is configured without jPOS or with {@code signoz.jpos.enabled=false}.
 */
class SigNozJposAutoConfigurationTest {

    private static final String CANARY = "s3cret";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SigNozAutoConfiguration.class))
            .withBean("openTelemetry", OpenTelemetry.class, OpenTelemetry::noop)
            .withPropertyValues("signoz.tracing.enabled=false");

    @AfterEach
    void resetDefaults() {
        JposLogSettings.resetDefaults();
    }

    @Test
    void listenerAndPublisherAreConfiguredWhenJposIsPresent() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(SigNozJposLogListener.class);
            assertThat(ctx).hasSingleBean(JposLogSettingsPublisher.class);
            assertThat(JposLogSettings.getDefaults().getWipe()).contains("52", "53", "55", "127.25");
        });
    }

    @Test
    void propertiesReachAListenerJposCreatedItselfAndAreWithdrawnOnClose() {
        runner.withPropertyValues("signoz.jpos.protect=2", "signoz.jpos.wipe=4,52")
                .run(ctx -> {
                    // What Q2 does for <log-listener class="..."/> in deploy/00_logger.xml.
                    SigNozJposLogListener fromXml = new SigNozJposLogListener();
                    Logger logger = (Logger) LoggerFactory.getLogger("SIGNOZ_JPOS");
                    ListAppender<ILoggingEvent> appender = new ListAppender<>();
                    appender.start();
                    logger.addAppender(appender);
                    logger.setLevel(Level.INFO);
                    try {
                        org.jpos.util.Logger jpos = new org.jpos.util.Logger();
                        jpos.addListener(fromXml);
                        ISOMsg msg = new ISOMsg("0200");
                        msg.set(4, "000000001000");
                        msg.set(52, CANARY);
                        msg.set(53, "kept-because-not-listed");
                        org.jpos.util.Logger.log(new LogEvent(new SimpleLogSource(jpos, "channel"), "send", msg));
                    } finally {
                        logger.detachAppender(appender);
                        logger.setLevel(null);
                    }
                    assertThat(appender.list).hasSize(1);
                    assertThat(appender.list.get(0).getFormattedMessage())
                            .contains("4=[WIPED]", "52=[WIPED]", "53=kept-because-not-listed")
                            .doesNotContain(CANARY);
                });
        assertThat(JposLogSettings.getDefaults()).isSameAs(JposLogSettings.builtIn());
    }

    @Test
    void aFieldListThatCannotBeAppliedStopsTheApplication() {
        runner.withPropertyValues("signoz.jpos.wipe=52,pinblock")
                .run(ctx -> assertThat(ctx).hasFailed()
                        .getFailure().hasStackTraceContaining("pinblock"));
    }

    @Test
    void disabledSkipsTheBeans() {
        runner.withPropertyValues("signoz.jpos.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(SigNozJposLogListener.class);
                    assertThat(ctx).doesNotHaveBean(JposLogSettingsPublisher.class);
                });
    }

    @Test
    void startsWithoutJposOnTheClasspath() {
        runner.withClassLoader(new FilteredClassLoader("org.jpos"))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).doesNotHaveBean(SigNozJposLogListener.class);
                    assertThat(ctx).doesNotHaveBean(JposLogSettingsPublisher.class);
                });
    }
}
