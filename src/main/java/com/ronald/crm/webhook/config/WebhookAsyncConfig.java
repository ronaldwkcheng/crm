package com.ronald.crm.webhook.config;

import java.util.concurrent.Executor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Executors for webhook delivery, kept separate from any other async work so a burst of slow subscriber
 * URLs can't starve unrelated background tasks. Events are first handed to a small bounded pool, which
 * looks up subscribers and records the deliveries; each delivery is then sent on a virtual thread of its
 * own, which can afford to sleep between retries.
 */
@Configuration
@EnableAsync
@EnableResilientMethods
public class WebhookAsyncConfig {

    public static final String EXECUTOR_BEAN_NAME = "webhookTaskExecutor";
    public static final String SEND_EXECUTOR_BEAN_NAME = "webhookSendExecutor";

    /** Deliveries being sent or waiting for a retry, so a long outage can't pile them up without limit. */
    private static final int MAX_DELIVERIES_IN_PROGRESS = 1000;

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

    @Bean(name = SEND_EXECUTOR_BEAN_NAME)
    public SimpleAsyncTaskExecutor webhookSendExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("webhook-send-");
        executor.setVirtualThreads(true);
        executor.setConcurrencyLimit(MAX_DELIVERIES_IN_PROGRESS);
        executor.setRejectTasksWhenLimitReached(true);
        return executor;
    }
}
