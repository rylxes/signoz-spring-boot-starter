package io.signoz.springboot.properties;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Derives {@code signoz.service-name} and {@code signoz.environment} from what the application
 * already declares, so they rarely need setting:
 *
 * <ul>
 *   <li>{@code signoz.service-name}: {@code OTEL_SERVICE_NAME} (or {@code otel.service.name}), which
 *       is what the OpenTelemetry agent exports under; else {@code spring.application.name}; else
 *       {@code application}.</li>
 *   <li>{@code signoz.environment}: the active Spring profiles, comma-separated; else
 *       {@code default}.</li>
 * </ul>
 *
 * <p>The values go into a property source added last, so anything set anywhere else, including
 * {@code SIGNOZ_SERVICE_NAME} in the environment, wins. Ordered last so the active profiles are
 * known by the time it runs.
 */
public class SigNozDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** Name of the property source holding the derived defaults. */
    public static final String PROPERTY_SOURCE_NAME = "signozDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> defaults = new LinkedHashMap<String, Object>();
        // A placeholder, resolved when bound, so a name set by a later property source still counts.
        defaults.put("signoz.service-name", "${otel.service.name:${spring.application.name:application}}");
        String[] profiles = activeProfiles(environment);
        if (profiles.length > 0) {
            defaults.put("signoz.environment", String.join(",", profiles));
        }
        environment.getPropertySources().remove(PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, defaults));
    }

    /**
     * The active profiles, or none when {@code spring.profiles.active} cannot be resolved (an unset
     * placeholder): a diagnostic tag must never be the reason an application fails to start.
     */
    private static String[] activeProfiles(ConfigurableEnvironment environment) {
        try {
            return environment.getActiveProfiles();
        } catch (IllegalArgumentException unresolvable) {
            return new String[0];
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
