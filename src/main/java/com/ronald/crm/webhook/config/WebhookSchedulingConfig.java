package com.ronald.crm.webhook.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on polling for due webhook deliveries. Off in tests: several cached application contexts share
 * one database there, and would send each other's deliveries.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "crm.webhook.polling-enabled", havingValue = "true", matchIfMissing = true)
public class WebhookSchedulingConfig {
}
