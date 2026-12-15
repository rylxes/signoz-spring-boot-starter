package io.signoz.springboot.autoconfigure;

import io.signoz.springboot.async.TracingTaskDecorator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link SigNozAsyncAutoConfiguration} with Spring Boot's own task execution
 * auto-configuration, so the MDC is checked on the executor an application really gets.
 */
class SigNozAsyncAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TaskExecutionAutoConfiguration.class, SigNozAsyncAutoConfiguration.class));

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void applicationTaskExecutorCarriesTheMdc() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(TracingTaskDecorator.class);
            assertThat(ctx).hasBean("sigNozTaskExecutorCustomizer");
            assertThat(mdcSeenByWorker(ctx.getBean("applicationTaskExecutor", ThreadPoolTaskExecutor.class)))
                    .isEqualTo("trace-1");
        });
    }

    /** With two TaskDecorator beans Spring Boot applies neither; the customizer still applies ours. */
    @Test
    void customizerAppliesTheDecoratorWhenItIsNotTheOnlyOne() {
        runner.withBean("otherDecorator", TaskDecorator.class, () -> runnable -> runnable)
                .run(ctx -> assertThat(mdcSeenByWorker(
                        ctx.getBean("applicationTaskExecutor", ThreadPoolTaskExecutor.class)))
                        .isEqualTo("trace-1"));
    }

    @Test
    void asyncDisabledSkipsBeans() {
        runner.withPropertyValues("signoz.async.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(TracingTaskDecorator.class);
                    assertThat(ctx).doesNotHaveBean("sigNozTaskExecutorCustomizer");
                });
    }

    private static String mdcSeenByWorker(ThreadPoolTaskExecutor executor) throws Exception {
        MDC.put("traceId", "trace-1");
        try {
            return executor.submit(() -> MDC.get("traceId")).get(5, TimeUnit.SECONDS);
        } finally {
            MDC.remove("traceId");
        }
    }
}
