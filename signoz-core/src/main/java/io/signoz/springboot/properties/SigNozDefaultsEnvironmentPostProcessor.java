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
        String[] profiles = environment.getActiveProfiles();
        if (profiles.length > 0) {
            defaults.put("signoz.environment", String.join(",", profiles));
        }
        environment.getPropertySources().remove(PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, defaults));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
