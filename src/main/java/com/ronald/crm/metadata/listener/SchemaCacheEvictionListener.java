package com.ronald.crm.metadata.listener;

import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.metadata.event.SchemaDeletedEvent;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Clears every cache that can hold a deleted schema, its properties or its associations. Whole caches are
 * cleared rather than single keys: schema deletes are rare, and the entries simply reload.
 */
@Component
@RequiredArgsConstructor
public class SchemaCacheEvictionListener {

    private static final List<String> CACHES = List.of(
            CacheNames.SCHEMAS,
            CacheNames.SCHEMA_LISTS,
            CacheNames.SCHEMA_PROPERTIES,
            CacheNames.SCHEMA_PROPERTY_LISTS,
            CacheNames.ASSOCIATIONS,
            CacheNames.ASSOCIATION_LISTS);

    private final CacheManager cacheManager;

    /** So that later reads in the deleting transaction itself don't get the deleted schema. */
    @EventListener
    public void evictInTransaction(SchemaDeletedEvent event) {
        evict();
    }

    /** Again after the commit: until then, other requests still read the old rows and can cache them again. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void evictAfterCommit(SchemaDeletedEvent event) {
        evict();
    }

    private void evict() {
        for (String name : CACHES) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
