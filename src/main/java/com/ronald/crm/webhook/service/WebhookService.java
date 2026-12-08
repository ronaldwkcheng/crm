package com.ronald.crm.webhook.service;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.webhook.assembler.WebhookAssembler;
import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookRepository;
import com.ronald.crm.webhook.validator.WebhookValidator;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class WebhookService {

    private final WebhookRepository webhookRepository;
    private final WebhookValidator webhookValidator;
    private final WebhookAssembler webhookAssembler;

    public WebhookResponse create(WebhookCreateRequest request) {
        webhookValidator.validateCreate(request);
        Webhook webhook = webhookAssembler.toEntity(request);
        return webhookAssembler.toResponse(webhookRepository.save(webhook));
    }

    @Transactional(readOnly = true)
    public WebhookResponse get(Long id) {
        return webhookAssembler.toResponse(findOrThrow(id));
    }

    @Transactional(readOnly = true)
    public Page<WebhookResponse> list(WebhookEventType eventType, Pageable pageable) {
        Page<Webhook> page = eventType == null
                ? webhookRepository.findAll(pageable)
                : webhookRepository.findByEventType(eventType, pageable);
        return page.map(webhookAssembler::toResponse);
    }

    public void delete(Long id) {
        webhookRepository.delete(findOrThrow(id));
    }

    private Webhook findOrThrow(Long id) {
        return webhookRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Webhook not found: " + id));
    }
}
