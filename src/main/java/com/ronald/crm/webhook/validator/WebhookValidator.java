package com.ronald.crm.webhook.validator;

import com.ronald.crm.common.exception.ConflictException;
import com.ronald.crm.webhook.repository.WebhookRepository;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class WebhookValidator {

    private final WebhookRepository webhookRepository;

    public void validateCreate(WebhookCreateRequest request) {
        if (webhookRepository.existsByEventTypeAndUrl(request.eventType(), request.url())) {
            throw new ConflictException(
                    "A webhook is already registered for event type " + request.eventType() + " and url " + request.url());
        }
    }
}
