package com.ronald.crm.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import com.ronald.crm.webhook.service.WebhookDeliveryLogCleanup;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.CronTask;

/** Uses its own in-memory database, since a cleanup would delete old rows from the shared one. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:webhook-log-cleanup;DB_CLOSE_DELAY=-1")
class WebhookDeliveryLogCleanupIntegrationTest {

    @Autowired
    private WebhookDeliveryLogCleanup cleanup;
    @Autowired
    private WebhookDeliveryRepository deliveries;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ScheduledAnnotationBeanPostProcessor scheduledTasks;

    @BeforeEach
    void emptyLog() {
        deliveries.deleteAll();
    }

    @Test
    void succeededDeliveriesAreDeletedAfterSevenDays() {
        Long old = store(WebhookDeliveryStatus.SUCCEEDED, Duration.ofDays(7).plusHours(1));
        Long recent = store(WebhookDeliveryStatus.SUCCEEDED, Duration.ofDays(7).minusHours(1));

        cleanup.deleteOldDeliveries();

        assertThat(deliveries.findAll()).extracting(WebhookDelivery::getId).containsExactly(recent).doesNotContain(old);
    }

    @Test
    void unsuccessfulDeliveriesAreDeletedAfterThirtyDays() {
        store(WebhookDeliveryStatus.FAILED, Duration.ofDays(30).plusHours(1));
        store(WebhookDeliveryStatus.PENDING, Duration.ofDays(30).plusHours(1));
        Long recentlyFailed = store(WebhookDeliveryStatus.FAILED, Duration.ofDays(30).minusHours(1));
        Long recentlyLost = store(WebhookDeliveryStatus.PENDING, Duration.ofDays(30).minusHours(1));

        cleanup.deleteOldDeliveries();

        assertThat(deliveries.findAll()).extracting(WebhookDelivery::getId).containsExactlyInAnyOrder(recentlyFailed, recentlyLost);
    }

    @Test
    void theCleanupIsScheduledDaily() {
        assertThat(scheduledTasks.getScheduledTasks())
                .filteredOn(task -> task.getTask().toString().contains("WebhookDeliveryLogCleanup"))
                .singleElement()
                .satisfies(task -> assertThat(((CronTask) task.getTask()).getExpression()).isEqualTo("0 0 3 * * *"));
    }

    private Long store(WebhookDeliveryStatus status, Duration age) {
        WebhookDelivery delivery = new WebhookDelivery();
        delivery.setWebhookId(1L);
        delivery.setEventType(WebhookEventType.INSTANCE_CREATED);
        delivery.setPayload("{}");
        delivery.setStatus(status);
        Long id = deliveries.save(delivery).getId();
        // Auditing sets createdDate on insert and never updates it, so it can only be backdated directly.
        jdbcTemplate.update("update webhook_delivery set created_date = ? where id = ?", Timestamp.from(Instant.now().minus(age)), id);
        return id;
    }
}
