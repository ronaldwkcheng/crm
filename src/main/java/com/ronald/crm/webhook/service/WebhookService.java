package com.ronald.crm.webhook.service;

import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.webhook.assembler.WebhookAssembler;
import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookRepository;
import com.ronald.crm.webhook.validator.WebhookValidator;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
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
    private final CacheManager cacheManager;

    @CacheEvict(cacheNames = CacheNames.WEBHOOK_SUBSCRIBERS, key = "#request.eventType()")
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

    /** Every webhook subscribed to {@code eventType}, cached since the dispatcher looks this up on every instance write. */
    @Cacheable(cacheNames = CacheNames.WEBHOOK_SUBSCRIBERS, key = "#eventType")
    @Transactional(readOnly = true)
    public List<WebhookSubscriber> findSubscribers(WebhookEventType eventType) {
        return webhookRepository.findByEventType(eventType).stream()
                .map(webhook -> new WebhookSubscriber(webhook.getId(), webhook.getUrl()))
                .toList();
    }

    public void delete(Long id) {
        Webhook webhook = findOrThrow(id);
        webhookRepository.delete(webhook);
        evictSubscribersCache(webhook.getEventType());
    }

    private Webhook findOrThrow(Long id) {
        return webhookRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Webhook not found: " + id));
    }

    // @CacheEvict can't key off a value only known after findOrThrow runs, so this evicts by hand,
    // the same way SchemaDefinitionService.evictCache() does for its own delete path.
    private void evictSubscribersCache(WebhookEventType eventType) {
        Cache cache = cacheManager.getCache(CacheNames.WEBHOOK_SUBSCRIBERS);
        if (cache != null) {
            cache.evict(eventType);
        }
    }
}
