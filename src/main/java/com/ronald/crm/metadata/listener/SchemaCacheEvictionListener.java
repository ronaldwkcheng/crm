package com.ronald.crm.metadata.listener;

import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.metadata.event.SchemaDeletedEvent;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Clears every cache that can hold a deleted schema, its properties or its associations. Whole caches are
 * cleared rather than single keys: schema deletes are rare, and the entries simply reload. The cache
 * manager repeats this after the commit.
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

    @EventListener
    public void onSchemaDeleted(SchemaDeletedEvent event) {
        for (String name : CACHES) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
