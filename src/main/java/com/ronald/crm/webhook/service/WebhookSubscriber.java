package com.ronald.crm.webhook.service;

/** A cache-friendly projection of {@link com.ronald.crm.webhook.domain.Webhook} for dispatch lookups. */
public record WebhookSubscriber(Long id, String url) {
}
