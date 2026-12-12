package io.signoz.springboot.properties;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Loads the service's masking file, a YAML file of {@code signoz.*} settings kept out of {@code application.yml}:
 * which profiles apply, the field names only this service logs ({@code field-strategies}) and name endings
 * ({@code field-endings}). The same file can be copied between services.
 *
 * <p>The file is {@code classpath:signoz-masking.yml}, used when it exists, or the location in
 * {@code signoz.logging.masking-file} (for example a {@code file:} path mounted from a ConfigMap), which must exist.
 * It is added below the application's own configuration, so {@code application.yml} and environment variables still
 * win; map settings such as {@code field-strategies} merge, entry by entry.
 *
 * <p>Fails closed: an unreadable file, a setting outside {@code signoz.*}, or a file that would turn masking or the
 * starter off stops the application, rather than leaving it to log in clear.
 */
public class SigNozMaskingFileEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** Name of the property source holding the masking file. */
    public static final String PROPERTY_SOURCE_NAME = "signozMaskingFile";

    /** Read when {@code signoz.logging.masking-file} is not set, and only if it exists. */
    public static final String DEFAULT_LOCATION = "classpath:signoz-masking.yml";

    private static final String LOCATION_PROPERTY = "signoz.logging.masking-file";

    private final ResourceLoader resourceLoader;

    public SigNozMaskingFileEnvironmentPostProcessor() {
        this(new DefaultResourceLoader());
    }

    SigNozMaskingFileEnvironmentPostProcessor(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String configured = environment.getProperty(LOCATION_PROPERTY);
        boolean explicit = configured != null && !configured.trim().isEmpty();
        String location = explicit ? configured.trim() : DEFAULT_LOCATION;
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            if (explicit) {
                throw new IllegalStateException(LOCATION_PROPERTY + " " + location + " does not exist");
            }
            return;
        }
        List<PropertySource<?>> documents;
        try {
            documents = new YamlPropertySourceLoader().load(PROPERTY_SOURCE_NAME, resource);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot read the SigNoz masking file " + location, e);
        }
        if (documents.size() > 1) {
            throw new IllegalStateException("The SigNoz masking file " + location
                    + " has " + documents.size() + " documents; use one (profile-specific settings belong in application.yml)");
        }
        environment.getPropertySources().remove(PROPERTY_SOURCE_NAME);
        if (documents.isEmpty()) {
            return;
        }
        PropertySource<?> file = documents.get(0);
        check(file, location);
        // Below the application's configuration, above the starter's derived defaults.
        if (environment.getPropertySources().contains(SigNozDefaultsEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addBefore(SigNozDefaultsEnvironmentPostProcessor.PROPERTY_SOURCE_NAME, file);
        } else {
            environment.getPropertySources().addLast(file);
        }
    }

    private static void check(PropertySource<?> file, String location) {
        if (!(file instanceof EnumerablePropertySource)) {
            throw new IllegalStateException("Cannot list the settings in the SigNoz masking file " + location);
        }
        for (String name : ((EnumerablePropertySource<?>) file).getPropertyNames()) {
            if (!name.toLowerCase(Locale.ROOT).startsWith("signoz.")) {
                throw new IllegalStateException("The SigNoz masking file " + location
                        + " may only hold signoz.* settings; found " + name);
            }
        }
        // Bound the way the starter binds them, so every spelling relaxed binding accepts (maskEnabled,
        // mask_enabled, ENABLED, FALSE) is caught, not just the canonical one.
        Binder binder = new Binder(ConfigurationPropertySources.from(file));
        for (String name : new String[]{"signoz.enabled", "signoz.logging.mask-enabled"}) {
            if (!binder.bind(name, Boolean.class).orElse(Boolean.TRUE)) {
                throw new IllegalStateException("The SigNoz masking file " + location + " cannot turn masking off ("
                        + name + "=false); set it in application configuration if that is really intended");
            }
        }
    }

    /** Before {@link SigNozDefaultsEnvironmentPostProcessor}, after Spring Boot has loaded the application's config. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 1;
    }
}
