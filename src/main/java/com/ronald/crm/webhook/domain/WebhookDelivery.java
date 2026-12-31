package com.ronald.crm.webhook.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * The record of one event being POSTed to one {@link Webhook}, including all its attempts. Never read in
 * order to send anything.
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

    /** The exact JSON body sent, the same for every attempt. */
    @Lob
    @Column(nullable = false, updatable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private WebhookDeliveryStatus status = WebhookDeliveryStatus.PENDING;

    /** Counts started attempts. */
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    /** Of the latest finished attempt; null when it got no response at all. */
    @Column(name = "last_http_status")
    private Integer lastHttpStatus;

    @Column(name = "last_error", length = 1000)
    private String lastError;
}
