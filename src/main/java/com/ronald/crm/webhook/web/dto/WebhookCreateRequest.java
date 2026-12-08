package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record WebhookCreateRequest(
        @NotNull WebhookEventType eventType,
        @NotBlank @Pattern(regexp = "^https?://.+", message = "must be an absolute http:// or https:// URL")
        String url) {
}
