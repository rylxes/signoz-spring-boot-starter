package io.signoz.springboot.jpos;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

/**
 * Publishes the application's {@code signoz.jpos.*} settings to every {@link SigNozJposLogListener}
 * that has none of its own, including those jPOS creates from {@code deploy/00_logger.xml}, and
 * restores the built-in defaults when the context closes.
 */
public class JposLogSettingsPublisher implements InitializingBean, DisposableBean {

    private final JposLogSettings settings;

    public JposLogSettingsPublisher(JposLogSettings settings) {
        this.settings = settings;
    }

    @Override
    public void afterPropertiesSet() {
        JposLogSettings.setDefaults(settings);
    }

    @Override
    public void destroy() {
        if (JposLogSettings.getDefaults() == settings) {
            JposLogSettings.resetDefaults();
        }
    }

    public JposLogSettings getSettings() {
        return settings;
    }
}
