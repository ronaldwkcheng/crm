package com.ronald.crm.common.web;

import java.util.List;
import org.springframework.data.domain.Page;

/**
 * Stable wire shape for a page of results, shared by REST and GraphQL, instead of serializing
 * Spring Data's {@link Page} (a {@code PageImpl}) directly: that type's JSON layout isn't a
 * contractually stable API, since it also carries internal-pagination-state fields
 * ({@code pageable}, {@code sort}, {@code first}, {@code last}, {@code numberOfElements},
 * {@code empty}) that aren't part of this API's actual contract. GraphQL additionally has no
 * generics, so every paginated query maps its {@link Page} onto one of the schema's concrete
 * {@code *Page} types; the Java side stays generic since field access there is purely
 * reflective (record component name -> GraphQL field name).
 */
public record PageDto<T>(List<T> content, long totalElements, int totalPages, int number, int size) {

    public static <T> PageDto<T> of(Page<T> page) {
        return new PageDto<>(page.getContent(), page.getTotalElements(), page.getTotalPages(),
                page.getNumber(), page.getSize());
    }
}
