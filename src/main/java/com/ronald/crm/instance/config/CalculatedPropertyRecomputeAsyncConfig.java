package com.ronald.crm.instance.config;

import java.util.concurrent.Executor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Bounded thread pool for CALCULATED property recompute, kept separate from the webhook dispatch
 * executor ({@code WebhookAsyncConfig}) so a large fan-out of dependent instances recomputing can't
 * starve webhook delivery, or vice versa. {@code @EnableAsync} is not repeated here -- it's already
 * registered application-wide by {@code WebhookAsyncConfig}.
 */
@Configuration
public class CalculatedPropertyRecomputeAsyncConfig {

    public static final String EXECUTOR_BEAN_NAME = "calculatedPropertyRecomputeTaskExecutor";

    @Bean(name = EXECUTOR_BEAN_NAME)
    public Executor calculatedPropertyRecomputeTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("calc-prop-recompute-");
        executor.initialize();
        return executor;
    }
}
