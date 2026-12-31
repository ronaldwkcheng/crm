package com.ronald.crm.webhook.repository;

import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import java.time.Instant;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, Long> {

    /** Returns 0 if the delivery is gone, i.e. its webhook was deleted. */
    @Modifying
    @Query("update WebhookDelivery d set d.attemptCount = d.attemptCount + 1, d.lastUpdatedDate = :now, "
            + "d.version = d.version + 1 where d.id = :id")
    int incrementAttemptCount(@Param("id") Long id, @Param("now") Instant now);

    @Modifying
    @Query("update WebhookDelivery d set d.status = :status, d.lastHttpStatus = :httpStatus, d.lastError = :error, "
            + "d.lastUpdatedDate = :now, d.version = d.version + 1 where d.id = :id")
    void updateOutcome(@Param("id") Long id, @Param("status") WebhookDeliveryStatus status,
                       @Param("httpStatus") Integer httpStatus, @Param("error") String error, @Param("now") Instant now);

    @Modifying
    @Query("delete from WebhookDelivery d where d.webhookId = :webhookId")
    void deleteByWebhookId(@Param("webhookId") Long webhookId);

    @Modifying
    @Query("delete from WebhookDelivery d where d.status in :statuses and d.createdDate < :cutoff")
    int deleteCreatedBefore(@Param("statuses") Collection<WebhookDeliveryStatus> statuses, @Param("cutoff") Instant cutoff);
}
