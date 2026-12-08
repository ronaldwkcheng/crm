package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;

public record WebhookResponse(
        Long id,
        WebhookEventType eventType,
        String url,
        Instant createdDate,
        Instant lastUpdatedDate,
        Long version) {
}
