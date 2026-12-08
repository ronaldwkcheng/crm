package com.ronald.crm.webhook.repository;

import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookEventType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookRepository extends JpaRepository<Webhook, Long> {

    boolean existsByEventTypeAndUrl(WebhookEventType eventType, String url);

    Page<Webhook> findByEventType(WebhookEventType eventType, Pageable pageable);
}
