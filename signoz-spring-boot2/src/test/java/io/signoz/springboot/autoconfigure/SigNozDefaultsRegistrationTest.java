package io.signoz.springboot.autoconfigure;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The service-name and environment fallbacks come from an {@code EnvironmentPostProcessor}, which only
 * a real {@code SpringApplication} runs (an {@code ApplicationContextRunner} does not). Proves it is
 * registered in this module's {@code META-INF/spring.factories}.
 */
class SigNozDefaultsRegistrationTest {

    /** No auto-configuration: only the post-processors run. */
    @Configuration
    static class Empty {
    }

    @Test
    void serviceNameAndEnvironmentFallBackToTheApplicationsOwnSettings() {
        assumeTrue(System.getenv("OTEL_SERVICE_NAME") == null && System.getProperty("otel.service.name") == null,
                "the host sets OTEL_SERVICE_NAME, which takes precedence");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Empty.class)
                .web(WebApplicationType.NONE)
                .properties("spring.application.name=fallback-app", "spring.profiles.active=qa")
                .run()) {
            assertThat(context.getEnvironment().getProperty("signoz.service-name")).isEqualTo("fallback-app");
            assertThat(context.getEnvironment().getProperty("signoz.environment")).isEqualTo("qa");
        }
    }

    @Test
    void theMaskingFileIsLoaded() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Empty.class)
                .web(WebApplicationType.NONE)
                .properties("signoz.logging.masking-file=classpath:registration-masking.yml")
                .run()) {
            assertThat(context.getEnvironment().getProperty("signoz.logging.field-endings.email")).isEqualTo("full");
        }
    }
}
