package io.signoz.springboot.autoconfigure;

import io.signoz.springboot.jpos.JposLogSettings;
import io.signoz.springboot.jpos.JposLogSettingsPublisher;
import io.signoz.springboot.jpos.SigNozJposLogListener;
import io.signoz.springboot.properties.SigNozJposProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configures jPOS logging through SLF4J when jPOS is on the classpath.
 *
 * <p>Validates {@code signoz.jpos.*} at startup (a field list that cannot be applied stops the
 * application) and publishes it to every {@link SigNozJposLogListener} without settings of its own,
 * including the ones Q2 creates from {@code deploy/00_logger.xml}. A {@link SigNozJposLogListener}
 * bean is provided for loggers built in code: {@code logger.addListener(listener)}.
 *
 * <p>Listeners are not attached to any jPOS logger here: declare them in the jPOS XML, where their
 * order against other listeners is visible.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.jpos.util.LogListener")
@ConditionalOnProperty(name = "signoz.jpos.enabled", havingValue = "true", matchIfMissing = true)
public class SigNozJposAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JposLogSettingsPublisher sigNozJposLogSettingsPublisher(SigNozJposProperties properties) {
        return new JposLogSettingsPublisher(JposLogSettings.from(properties));
    }

    @Bean
    @ConditionalOnMissingBean
    public SigNozJposLogListener sigNozJposLogListener(JposLogSettingsPublisher publisher) {
        // Follows the published settings, so it matches the XML-declared listeners.
        return new SigNozJposLogListener();
    }
}
