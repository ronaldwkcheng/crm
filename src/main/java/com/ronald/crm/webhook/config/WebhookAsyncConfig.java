package com.ronald.crm.webhook.config;

import java.util.concurrent.Executor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Bounded thread pool for webhook delivery, kept separate from any other async work so a burst of
 * slow subscriber URLs can't starve unrelated background tasks (there are none today, but this keeps
 * the dispatcher from ever assuming it owns the default executor).
 */
@Configuration
@EnableAsync
public class WebhookAsyncConfig {

    public static final String EXECUTOR_BEAN_NAME = "webhookTaskExecutor";

    @Bean(name = EXECUTOR_BEAN_NAME)
    public Executor webhookTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("webhook-dispatch-");
        executor.initialize();
        return executor;
    }
}
