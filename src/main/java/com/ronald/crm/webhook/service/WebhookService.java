package com.ronald.crm.webhook.service;

import com.ronald.crm.common.PageDto;
import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.webhook.assembler.WebhookAssembler;
import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import com.ronald.crm.webhook.repository.WebhookRepository;
import com.ronald.crm.webhook.validator.WebhookValidator;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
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
    private final WebhookDeliveryRepository webhookDeliveryRepository;
    private final WebhookValidator webhookValidator;
    private final WebhookAssembler webhookAssembler;
    private final CacheManager cacheManager;

    public WebhookResponse create(WebhookCreateRequest request) {
        webhookValidator.validateCreate(request);
        Webhook webhook = webhookAssembler.toEntity(request);
        WebhookResponse response = webhookAssembler.toResponse(webhookRepository.save(webhook));
        evictSubscribersCache();
        return response;
    }

    @Transactional(readOnly = true)
    public WebhookResponse get(Long id) {
        return webhookAssembler.toResponse(findOrThrow(id));
    }

    @Transactional(readOnly = true)
    public PageDto<WebhookResponse> list(WebhookEventType eventType, String schemaInternalName, Pageable pageable) {
        Page<Webhook> page;
        if (eventType != null && schemaInternalName != null) {
            page = webhookRepository.findByEventTypeAndSchemaInternalName(eventType, schemaInternalName, pageable);
        } else if (eventType != null) {
            page = webhookRepository.findByEventType(eventType, pageable);
        } else if (schemaInternalName != null) {
            page = webhookRepository.findBySchemaInternalName(schemaInternalName, pageable);
        } else {
            page = webhookRepository.findAll(pageable);
        }
        return PageDto.of(page.map(webhookAssembler::toResponse));
    }

    /**
     * Every webhook subscribed to {@code eventType} for {@code schemaInternalName}: that schema's own
     * registrations plus every all-schema one. Cached since the dispatcher looks this up on every
     * instance write.
     */
    @Cacheable(cacheNames = CacheNames.WEBHOOK_SUBSCRIBERS, key = "#eventType + ':' + #schemaInternalName")
    @Transactional(readOnly = true)
    public List<WebhookSubscriber> findSubscribers(WebhookEventType eventType, String schemaInternalName) {
        return webhookRepository.findSubscribed(eventType, schemaInternalName).stream()
                .map(webhook -> new WebhookSubscriber(webhook.getId(), webhook.getUrl()))
                .toList();
    }

    public void delete(Long id) {
        Webhook webhook = findOrThrow(id);
        webhookDeliveryRepository.deleteByWebhookId(id);
        webhookRepository.delete(webhook);
        evictSubscribersCache();
    }

    /**
     * Deletes the webhooks registered for just this schema. Unlike {@link #delete}, it keeps their
     * delivery log, since retries stop once a delivery's row is gone and the last events may still be on
     * their way. The daily cleanup removes those rows.
     */
    public void deleteForSchema(String schemaInternalName) {
        webhookRepository.deleteForSchema(schemaInternalName);
        evictSubscribersCache();
    }

    private Webhook findOrThrow(Long id) {
        return webhookRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Webhook not found: " + id));
    }

    // Cache entries are keyed by (eventType, schemaInternalName), but an all-schema registration
    // (schemaInternalName == null) feeds into every per-schema entry for its event type, so there is no
    // single key to evict precisely; clearing the whole cache is simplest and safe given how
    // infrequently webhook registrations change relative to instance writes.
    private void evictSubscribersCache() {
        Cache cache = cacheManager.getCache(CacheNames.WEBHOOK_SUBSCRIBERS);
        if (cache != null) {
            cache.clear();
        }
    }
}
