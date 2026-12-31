package com.ronald.crm.webhook.assembler;

import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import org.springframework.stereotype.Component;

@Component
public class WebhookAssembler {

    public Webhook toEntity(WebhookCreateRequest request) {
        if (request == null) {
            return null;
        }
        Webhook webhook = new Webhook();
        webhook.setEventType(request.eventType());
        webhook.setUrl(request.url());
        webhook.setSchemaInternalName(request.schemaInternalName());
        return webhook;
    }

    public WebhookResponse toResponse(Webhook webhook) {
        if (webhook == null) {
            return null;
        }
        return new WebhookResponse(
                webhook.getId(),
                webhook.getEventType(),
                webhook.getUrl(),
                webhook.getSchemaInternalName(),
                webhook.getCreatedDate(),
                webhook.getLastUpdatedDate(),
                webhook.getVersion());
    }
}
