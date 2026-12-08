package com.ronald.crm.webhook.validator;

import com.ronald.crm.common.exception.ConflictException;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.metadata.repository.SchemaDefinitionRepository;
import com.ronald.crm.webhook.repository.WebhookRepository;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class WebhookValidator {

    private final WebhookRepository webhookRepository;
    private final SchemaDefinitionRepository schemaDefinitionRepository;

    public void validateCreate(WebhookCreateRequest request) {
        if (request.schemaInternalName() != null && !schemaDefinitionRepository.existsByInternalName(request.schemaInternalName())) {
            throw new NotFoundException("Schema not found: " + request.schemaInternalName());
        }
        if (webhookRepository.existsByEventTypeAndUrlAndSchemaInternalName(request.eventType(), request.url(), request.schemaInternalName())) {
            throw new ConflictException("A webhook is already registered for event type " + request.eventType()
                    + ", url " + request.url() + " and schema " + (request.schemaInternalName() == null ? "(all)" : request.schemaInternalName()));
        }
    }
}
