package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record WebhookCreateRequest(
        @NotNull WebhookEventType eventType,
        @NotBlank @Pattern(regexp = "^https?://.+", message = "must be an absolute http:// or https:// URL")
        String url,
        // Omit to subscribe to this event for every schema; set to scope delivery to one schema only.
        @Pattern(regexp = "^[a-zA-Z][a-zA-Z0-9_]*$", message = "must start with a letter and contain only letters, digits or underscores")
        String schemaInternalName) {
}
