package io.signoz.springboot.autoconfigure;

import io.signoz.springboot.async.TracingTaskDecorator;
import io.signoz.springboot.properties.SigNozAsyncProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Auto-configures async MDC context propagation for Spring Boot 3.x.
 *
 * <p>Registers a {@link TracingTaskDecorator} and a {@link ThreadPoolTaskExecutorCustomizer}
 * that applies the decorator to every {@code ThreadPoolTaskExecutor} built by Spring Boot's
 * {@code ThreadPoolTaskExecutorBuilder}.
 *
 * <p>The customizer replaces {@code TaskExecutorCustomizer}, which Spring Boot 3.2 deprecated
 * and 3.4 removed; a method returning it made the application fail to start on 3.4 and later.
 * The customizer type exists from 3.2, so it sits in a nested class that is skipped on 3.0 and
 * 3.1. There,
 * Spring Boot still applies the {@link TracingTaskDecorator} bean to its own executor, as it
 * does with any single {@code TaskDecorator} bean.
 */
@Configuration
@ConditionalOnProperty(name = "signoz.async.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SigNozAsyncProperties.class)
public class SigNozAsyncAutoConfiguration {

    /**
     * Creates the {@link TracingTaskDecorator} bean.
     *
     * @return a new task decorator instance
     */
    @Bean
    @ConditionalOnMissingBean
    public TracingTaskDecorator tracingTaskDecorator() {
        return new TracingTaskDecorator();
    }

    /** Spring Boot 3.2+: applies the decorator through the builder's customizers. */
    @Configuration
    @ConditionalOnClass(name = "org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer")
    static class ThreadPoolCustomizerConfiguration {

        /**
         * Creates a {@link ThreadPoolTaskExecutorCustomizer} that applies the tracing task
         * decorator to all task executors built by Spring Boot.
         *
         * @param decorator the tracing task decorator
         * @return a customizer that sets the decorator
         */
        @Bean
        @ConditionalOnMissingBean
        public ThreadPoolTaskExecutorCustomizer sigNozTaskExecutorCustomizer(TracingTaskDecorator decorator) {
            return executor -> executor.setTaskDecorator(decorator);
        }
    }
}
