package com.ronald.crm.webhook.repository;

import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, Long> {

    @Query("select d.id from WebhookDelivery d where d.status = :status and d.nextAttemptAt <= :now "
            + "order by d.nextAttemptAt, d.id")
    List<Long> findDueIds(@Param("status") WebhookDeliveryStatus status, @Param("now") Instant now, Limit limit);

    /**
     * Atomically takes a due delivery for one attempt; returns 0 if it is finished or someone else has it.
     * The WHERE clause is the actual guard, so this is safe across threads and app instances.
     */
    @Modifying
    @Query("update WebhookDelivery d set d.attemptCount = d.attemptCount + 1, d.nextAttemptAt = :leaseUntil, "
            + "d.lastUpdatedDate = :now, d.version = d.version + 1 "
            + "where d.id = :id and d.status = com.ronald.crm.webhook.domain.WebhookDeliveryStatus.PENDING and d.nextAttemptAt <= :now")
    int claim(@Param("id") Long id, @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil);

    /**
     * Records the outcome of attempt number {@code attempt}, where {@code PENDING} means it failed and is
     * to be sent again at {@code nextAttemptAt}; returns 0 if that attempt lost its lease and
     * a later one has taken over, whose outcome must not be overwritten.
     */
    @Modifying
    @Query("update WebhookDelivery d set d.status = :status, d.nextAttemptAt = :nextAttemptAt, d.lastHttpStatus = :httpStatus, d.lastError = :error, "
            + "d.lastUpdatedDate = :now, d.version = d.version + 1 "
            + "where d.id = :id and d.status = com.ronald.crm.webhook.domain.WebhookDeliveryStatus.PENDING and d.attemptCount = :attempt")
    int recordOutcome(@Param("id") Long id, @Param("attempt") int attempt, @Param("status") WebhookDeliveryStatus status,
                      @Param("nextAttemptAt") Instant nextAttemptAt, @Param("httpStatus") Integer httpStatus, @Param("error") String error, @Param("now") Instant now);

    @Modifying
    @Query("delete from WebhookDelivery d where d.webhookId = :webhookId")
    void deleteByWebhookId(@Param("webhookId") Long webhookId);
}
