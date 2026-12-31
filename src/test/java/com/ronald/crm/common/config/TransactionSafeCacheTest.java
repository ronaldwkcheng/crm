package com.ronald.crm.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.common.web.BatchExecutor;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import com.ronald.crm.metadata.service.SchemaPropertyService;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyResponse;
import com.ronald.crm.metadata.web.dto.SchemaPropertyUpdateRequest;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What another request caches just before a transaction ends must not outlive it. Not
 * {@code @Transactional}: the evictions under test happen when a real transaction completes.
 */
@SpringBootTest
class TransactionSafeCacheTest {

    private static final String SCHEMA = "transaction_safe_cache_test";
    private static final String PROPERTY = "notes";
    private static final WebhookEventType EVENT = WebhookEventType.INSTANCE_DELETED;

    @Autowired
    private SchemaDefinitionService schemas;

    @Autowired
    private SchemaPropertyService properties;

    @Autowired
    private WebhookService webhooks;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private SchemaPropertyResponse property;

    @BeforeEach
    void createSchema() {
        deleteSchema();
        schemas.create(new SchemaDefinitionCreateRequest("Schema", SCHEMA, null, null));
        property = properties.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Old", PROPERTY, null, null, PropertyType.STRING, null, null, null, null, null, null, null));
    }

    /** Also deletes the webhooks registered for the schema. */
    @AfterEach
    void deleteSchema() {
        try {
            schemas.delete(SCHEMA, true);
        } catch (NotFoundException alreadyDeleted) {
            // Nothing to clean up.
        }
    }

    @Test
    void aBatchUpdateLeavesNoOldValueInTheCache() {
        SchemaPropertyUpdateRequest update = new SchemaPropertyUpdateRequest(
                "New", null, null, PropertyVisibility.VISIBLE, false, property.version());

        runInBatch(() -> {
            properties.update(SCHEMA, PROPERTY, update);
            asAnotherRequest(() -> {
                properties.list(SCHEMA);
                schemas.get(SCHEMA);
            });
        });

        assertThat(properties.get(SCHEMA, PROPERTY).displayName()).isEqualTo("New");
        assertThat(properties.list(SCHEMA)).extracting(SchemaPropertyResponse::displayName).containsExactly("New");
        assertThat(schemas.get(SCHEMA).properties()).extracting(SchemaPropertyResponse::displayName).containsExactly("New");
    }

    @Test
    void aBatchDeleteLeavesNoDeletedPropertyInTheCache() {
        runInBatch(() -> {
            properties.delete(SCHEMA, PROPERTY);
            asAnotherRequest(() -> properties.get(SCHEMA, PROPERTY));
        });

        assertThatThrownBy(() -> properties.get(SCHEMA, PROPERTY)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void webhookChangesReachTheSubscribersCache() {
        Long id = inTransaction(() -> {
            Long created = webhooks.create(new WebhookCreateRequest(EVENT, "http://localhost:1/hook", SCHEMA)).id();
            asAnotherRequest(() -> webhooks.findSubscribers(EVENT, SCHEMA));
            return created;
        });
        assertThat(webhooks.findSubscribers(EVENT, SCHEMA)).anyMatch(subscriber -> subscriber.id().equals(id));

        inTransaction(() -> {
            webhooks.delete(id);
            asAnotherRequest(() -> webhooks.findSubscribers(EVENT, SCHEMA));
            return null;
        });
        assertThat(webhooks.findSubscribers(EVENT, SCHEMA)).noneMatch(subscriber -> subscriber.id().equals(id));
    }

    @Test
    void aRolledBackChangeIsNotLeftInTheCache() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            properties.update(SCHEMA, PROPERTY, new SchemaPropertyUpdateRequest(
                    "Never saved", null, null, PropertyVisibility.VISIBLE, false, property.version()));
            status.setRollbackOnly();
        });

        assertThat(properties.get(SCHEMA, PROPERTY).displayName()).isEqualTo("Old");
    }

    @Test
    void laterReadsInTheSameTransactionSeeTheChange() {
        inTransaction(() -> {
            properties.list(SCHEMA);
            properties.delete(SCHEMA, PROPERTY);
            assertThat(properties.list(SCHEMA)).isEmpty();
            return null;
        });
    }

    private void runInBatch(Runnable action) {
        var result = BatchExecutor.runPartialSuccess(List.of(action), transactionManager, item -> {
            item.run();
            return null;
        });
        assertThat(result.errorCount()).as(result.toString()).isZero();
    }

    private <T> T inTransaction(Supplier<T> action) {
        return new TransactionTemplate(transactionManager).execute(status -> action.get());
    }

    /** Another request can't see the open transaction's changes, so it reads, and caches, the old data. */
    private void asAnotherRequest(Runnable read) {
        TransactionTemplate other = new TransactionTemplate(transactionManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        other.executeWithoutResult(status -> read.run());
    }
}
