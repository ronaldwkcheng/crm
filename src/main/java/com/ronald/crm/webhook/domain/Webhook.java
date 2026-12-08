package com.ronald.crm.webhook.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/** A subscription: deliver {@link #eventType} notifications to {@link #url} when it fires. */
@Getter
@Setter
@Entity
@Table(name = "webhook", uniqueConstraints = @UniqueConstraint(columnNames = {"event_type", "url"}))
public class Webhook extends BaseAuditableEntity {

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, updatable = false)
    private WebhookEventType eventType;

    @Column(nullable = false, updatable = false, length = 500)
    private String url;
}
