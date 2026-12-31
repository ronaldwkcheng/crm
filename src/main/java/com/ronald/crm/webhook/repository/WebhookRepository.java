package com.ronald.crm.webhook.repository;

import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookEventType;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookRepository extends JpaRepository<Webhook, Long> {

    // Spring Data translates a null schemaInternalName parameter to "IS NULL" for this equality check.
    boolean existsByEventTypeAndUrlAndSchemaInternalName(WebhookEventType eventType, String url, String schemaInternalName);

    Page<Webhook> findByEventType(WebhookEventType eventType, Pageable pageable);

    Page<Webhook> findBySchemaInternalName(String schemaInternalName, Pageable pageable);

    Page<Webhook> findByEventTypeAndSchemaInternalName(WebhookEventType eventType, String schemaInternalName, Pageable pageable);

    // Backs WebhookService.findSubscribers, the per-dispatch lookup of every webhook subscribed to one
    // event type for one schema: schema-scoped registrations for that schema, plus every all-schema one.
    @Query("select w from Webhook w where w.eventType = :eventType "
            + "and (w.schemaInternalName = :schemaInternalName or w.schemaInternalName is null)")
    List<Webhook> findSubscribed(@Param("eventType") WebhookEventType eventType, @Param("schemaInternalName") String schemaInternalName);

    @Modifying
    @Query("delete from Webhook w where w.schemaInternalName = :schemaInternalName")
    void deleteForSchema(@Param("schemaInternalName") String schemaInternalName);
}
