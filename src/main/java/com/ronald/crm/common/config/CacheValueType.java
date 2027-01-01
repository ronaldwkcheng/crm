package com.ronald.crm.common.config;

import com.ronald.crm.metadata.web.dto.*;
import com.ronald.crm.webhook.service.WebhookSubscriber;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.type.TypeFactory;

import java.util.List;
import java.util.function.Function;

/**
 * Each Redis cache's name (see {@link CacheNames}) paired with the exact Jackson type its values are stored
 * as, so {@link CacheConfig} can build every cache's {@code RedisCacheConfiguration} from one table instead
 * of repeating the name/type pairing by hand. {@link CacheNames} itself stays a plain string constants
 * class, since {@code @Cacheable} and friends need a compile-time constant {@code String}, not an enum.
 */
@RequiredArgsConstructor
enum CacheValueType {

    SCHEMAS(CacheNames.SCHEMAS,
            types -> types.constructType(SchemaDefinitionResponse.class)),
    SCHEMA_LISTS(CacheNames.SCHEMA_LISTS,
            types -> types.constructParametricType(PageImpl.class, SchemaDefinitionResponse.class)),
    SCHEMA_PROPERTIES(CacheNames.SCHEMA_PROPERTIES,
            types -> types.constructType(SchemaPropertyResponse.class)),
    SCHEMA_PROPERTY_LISTS(CacheNames.SCHEMA_PROPERTY_LISTS,
            types -> types.constructCollectionType(List.class, SchemaPropertyResponse.class)),
    ENUM_TYPES(CacheNames.ENUM_TYPES,
            types -> types.constructType(EnumTypeResponse.class)),
    ENUM_TYPE_LISTS(CacheNames.ENUM_TYPE_LISTS,
            types ->
                    types.constructParametricType(PageImpl.class, EnumTypeResponse.class)),
    ENUM_VALUE_LISTS(CacheNames.ENUM_VALUE_LISTS,
            types -> types.constructCollectionType(List.class, EnumValueResponse.class)),
    ASSOCIATIONS(CacheNames.ASSOCIATIONS,
            types -> types.constructType(SchemaAssociationResponse.class)),
    ASSOCIATION_LISTS(CacheNames.ASSOCIATION_LISTS,
            types -> types.constructParametricType(PageImpl.class, SchemaAssociationResponse.class)),
    WEBHOOK_SUBSCRIBERS(CacheNames.WEBHOOK_SUBSCRIBERS,
            types -> types.constructCollectionType(List.class, WebhookSubscriber.class));

    @Getter
    private final String cacheName;
    private final Function<TypeFactory, JavaType> valueType;

    JavaType valueType(TypeFactory types) {
        return valueType.apply(types);
    }
}
