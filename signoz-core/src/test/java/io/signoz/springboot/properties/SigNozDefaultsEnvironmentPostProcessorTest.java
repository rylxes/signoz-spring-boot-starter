package io.signoz.springboot.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SigNozDefaultsEnvironmentPostProcessorTest {

    /** An environment with no OS variables or system properties, so the host running the test cannot leak in. */
    private static StandardEnvironment environment(Map<String, Object> config, Map<String, Object> osEnv) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, osEnv));
        env.getPropertySources().addLast(new MapPropertySource("application", config));
        new SigNozDefaultsEnvironmentPostProcessor().postProcessEnvironment(env, null);
        return env;
    }

    private static SigNozProperties bind(Map<String, Object> config, Map<String, Object> osEnv) {
        return Binder.get(environment(config, osEnv)).bind("signoz", SigNozProperties.class)
                .orElseGet(SigNozProperties::new);
    }

    private static Map<String, Object> map(String... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            m.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return m;
    }

    @Test
    void nothingConfiguredKeepsTheOldDefaults() {
        SigNozProperties props = bind(map(), Collections.<String, Object>emptyMap());
        assertThat(props.getServiceName()).isEqualTo("application");
        assertThat(props.getEnvironment()).isEqualTo("default");
    }

    @Test
    void serviceNameFallsBackToSpringApplicationName() {
        assertThat(bind(map("spring.application.name", "arca-service"), Collections.<String, Object>emptyMap())
                .getServiceName()).isEqualTo("arca-service");
    }

    @Test
    void otelServiceNameBeatsSpringApplicationName() {
        // What the OpenTelemetry agent exports under, so the starter's own records agree with it.
        assertThat(bind(map("spring.application.name", "arca-service"), map("OTEL_SERVICE_NAME", "arca-prod"))
                .getServiceName()).isEqualTo("arca-prod");
    }

    @Test
    void explicitServiceNameBeatsEveryFallback() {
        assertThat(bind(map("signoz.service-name", "explicit", "spring.application.name", "arca-service"),
                map("OTEL_SERVICE_NAME", "arca-prod")).getServiceName()).isEqualTo("explicit");
        assertThat(bind(map("spring.application.name", "arca-service"),
                map("OTEL_SERVICE_NAME", "arca-prod", "SIGNOZ_SERVICE_NAME", "from-env")).getServiceName())
                .isEqualTo("from-env");
    }

    @Test
    void environmentFallsBackToTheActiveProfiles() {
        assertThat(bind(map("spring.profiles.active", "dev"), Collections.<String, Object>emptyMap())
                .getEnvironment()).isEqualTo("dev");
        assertThat(bind(map("spring.profiles.active", "dev,eu"), Collections.<String, Object>emptyMap())
                .getEnvironment()).isEqualTo("dev,eu");
    }

    @Test
    void explicitEnvironmentBeatsTheActiveProfiles() {
        assertThat(bind(map("signoz.environment", "production", "spring.profiles.active", "prod"),
                Collections.<String, Object>emptyMap()).getEnvironment()).isEqualTo("production");
    }

    @Test
    void anUnresolvableActiveProfileLeavesTheEnvironmentAtItsDefault() {
        // A diagnostic tag must never be the reason an application fails to start.
        assertThat(bind(map("spring.profiles.active", "${app.profile}"), Collections.<String, Object>emptyMap())
                .getEnvironment()).isEqualTo("default");
    }

    @Test
    void defaultsAreTheLowestPrecedenceSource() {
        StandardEnvironment env = environment(map(), Collections.<String, Object>emptyMap());
        assertThat(env.getPropertySources().stream().reduce((first, second) -> second).get().getName())
                .isEqualTo(SigNozDefaultsEnvironmentPostProcessor.PROPERTY_SOURCE_NAME);
    }
}
