package com.ronald.crm.common.config;

import java.util.List;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.std.StdDeserializer;

/**
 * Reconstructs a {@link PageImpl} cached in Redis. PageImpl has no default constructor or other usable
 * creator, so plain Jackson databinding can serialize it (with the warning Spring Data itself logs at
 * startup about its JSON shape not being stable) but never deserialize it; this teaches the cache's own
 * mapper how, from the same "content"/"number"/"size"/"totalElements" properties a PageImpl serializes as.
 * The reconstructed Pageable only carries page number and size, not sort: callers key these caches by the
 * pageable they asked for, so a cache hit is always read back against that same request.
 */
final class PageImplDeserializer extends StdDeserializer<PageImpl<?>> {

    private final JavaType contentType;

    PageImplDeserializer() {
        this(null);
    }

    private PageImplDeserializer(JavaType contentType) {
        super(PageImpl.class);
        this.contentType = contentType;
    }

    @Override
    public ValueDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
        JavaType type = property != null ? property.getType() : ctxt.getContextualType();
        JavaType resolved = type != null && type.hasGenericTypes() ? type.containedTypeOrUnknown(0) : null;
        return resolved != null ? new PageImplDeserializer(resolved) : this;
    }

    @Override
    public PageImpl<?> deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
        JsonNode node = ctxt.readTree(p);

        JavaType elementType = contentType != null ? contentType : ctxt.constructType(Object.class);
        JavaType listType = ctxt.getTypeFactory().constructCollectionType(List.class, elementType);
        List<?> content = node.has("content") ? ctxt.readTreeAsValue(node.get("content"), listType) : List.of();

        int size = node.path("size").asInt(content.size());
        int number = node.path("number").asInt(0);
        long total = node.path("totalElements").asLong(content.size());
        Pageable pageable = size > 0 ? PageRequest.of(number, size) : Pageable.unpaged();

        return new PageImpl<>(content, pageable, total);
    }
}
