package com.ronald.crm.webhook.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * One event to be POSTed to one {@link Webhook}, stored in the same transaction as the instance write
 * that caused it, so it exists if and only if that write was committed and survives a restart.
 */
@Getter
@Setter
@Entity
@Table(name = "webhook_delivery")
public class WebhookDelivery extends BaseAuditableEntity {

    /** Not a foreign key: the webhook may be deleted while a delivery to it is being stored or sent. */
    @Column(name = "webhook_id", nullable = false, updatable = false)
    private Long webhookId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, updatable = false)
    private WebhookEventType eventType;

    /** The exact JSON body to send, fixed when the event happened. */
    @Lob
    @Column(nullable = false, updatable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private WebhookDeliveryStatus status = WebhookDeliveryStatus.PENDING;

    /** Counts started attempts, including one whose outcome was never recorded because the app stopped. */
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    /** When a {@code PENDING} delivery may next be claimed; a claim moves it ahead to act as a lease. */
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    /** Of the latest attempt with a known outcome; null when it got no response at all. */
    @Column(name = "last_http_status")
    private Integer lastHttpStatus;

    @Column(name = "last_error", length = 1000)
    private String lastError;
}
