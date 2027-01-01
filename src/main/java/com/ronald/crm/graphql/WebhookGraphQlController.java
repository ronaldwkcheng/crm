package com.ronald.crm.graphql;

import com.ronald.crm.graphql.dto.PageDto;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;

/**
 * No updateWebhook mutation: every {@code Webhook} field is immutable after creation (see REST's
 * {@code Webhook} entity), so changing a registration means deleting it and creating a new one, same as
 * REST.
 */
@Controller
@Validated
@RequiredArgsConstructor
public class WebhookGraphQlController {

    private final WebhookService webhookService;

    @QueryMapping
    public WebhookResponse webhook(@Argument Long id) {
        return webhookService.get(id);
    }

    @QueryMapping
    public PageDto<WebhookResponse> webhooks(@Argument WebhookEventType eventType, @Argument String schemaInternalName,
                                              @Argument int page, @Argument int size) {
        return PageDto.of(webhookService.list(eventType, schemaInternalName, PageRequest.of(page, size)));
    }

    @MutationMapping
    public WebhookResponse createWebhook(@Argument @Valid WebhookCreateRequest input) {
        return webhookService.create(input);
    }

    @MutationMapping
    public boolean deleteWebhook(@Argument Long id) {
        webhookService.delete(id);
        return true;
    }
}
