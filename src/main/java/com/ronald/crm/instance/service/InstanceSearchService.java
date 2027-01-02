package com.ronald.crm.instance.service;

import com.ronald.crm.common.PageDto;
import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.repository.InstancePropertyValueRepository;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import com.ronald.crm.instance.web.dto.InstanceSearchRequest;
import com.ronald.crm.instance.web.dto.InstanceSort;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 4: wires {@link InstanceSearchQuerySupport}'s generated WHERE expression into a real paginated,
 * sortable query, the way {@link InstanceQueryService} does for the older, flat-filter {@code /query}.
 * Sorting still only supports the instance's own properties (no dotted association path), since ordering
 * by a possibly-multi-valued associated property isn't something this feature was asked to support.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InstanceSearchService {

    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;
    private final InstancePropertyValueMapper instancePropertyValueMapper;
    private final InstanceEavQuerySupport eavQuerySupport;
    private final InstanceSearchQuerySupport searchQuerySupport;
    private final EntityManager entityManager;

    public PageDto<InstanceResponse> search(String schemaInternalName, InstanceSearchRequest request) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        Map<String, SchemaProperty> propertiesByName = schemaPropertyRepository.findBySchemaDefinition(schema).stream()
                .collect(Collectors.toMap(SchemaProperty::getInternalName, p -> p));

        List<InstanceSort> sorts = request.sort() != null ? request.sort() : List.of();
        int page = request.page() != null ? request.page() : 0;
        int size = eavQuerySupport.resolvePageSize(request.size());

        Map<String, Object> params = new LinkedHashMap<>();
        String whereExpression = searchQuerySupport.buildWhereExpression(request.criteria(), schema, propertiesByName, params);

        StringBuilder sortJoins = new StringBuilder();
        List<String> orderClauses = new ArrayList<>();
        List<String> orderColumns = new ArrayList<>();
        int sortIndex = 0;
        for (InstanceSort sort : sorts) {
            SchemaProperty property = eavQuerySupport.requireProperty(propertiesByName, sort.property());
            String alias = "sort" + sortIndex;
            sortJoins.append("LEFT JOIN InstancePropertyValue ").append(alias).append(" ON ").append(alias)
                    .append(".instance = i AND ").append(alias).append(".property.id = :sortPid").append(sortIndex).append(" ");
            params.put("sortPid" + sortIndex, property.getId());
            String column = eavQuerySupport.valueExpression(alias, property);
            orderColumns.add(column);
            orderClauses.add(column + " " + sort.direction());
            sortIndex++;
        }

        // H2 (and standard SQL) require every ORDER BY expression to appear in a DISTINCT select list,
        // so sort columns are selected alongside the instance when present.
        String selectClause = orderColumns.isEmpty() ? "SELECT DISTINCT i" : "SELECT DISTINCT i, " + String.join(", ", orderColumns);
        String jpql = selectClause + " FROM SchemaInstance i " + sortJoins
                + "WHERE i.schemaDefinition.id = :schemaId AND (" + whereExpression + ") "
                + (orderClauses.isEmpty() ? "" : "ORDER BY " + String.join(", ", orderClauses));
        params.put("schemaId", schema.getId());

        Query rawQuery = entityManager.createQuery(jpql);
        params.forEach(rawQuery::setParameter);
        rawQuery.setFirstResult(page * size);
        rawQuery.setMaxResults(size);
        List<?> rawResults = rawQuery.getResultList();

        List<SchemaInstance> instances = orderColumns.isEmpty()
                ? rawResults.stream().map(SchemaInstance.class::cast).toList()
                : rawResults.stream().map(row -> (SchemaInstance) ((Object[]) row)[0]).toList();

        long total = countMatching(schema, request.criteria(), propertiesByName);
        List<InstanceResponse> content = instances.stream().map(instance -> toResponse(schema, instance)).toList();
        return PageDto.of(new PageImpl<>(content, PageRequest.of(page, size), total));
    }

    private long countMatching(SchemaDefinition schema, SearchCriteria criteria, Map<String, SchemaProperty> propertiesByName) {
        Map<String, Object> params = new LinkedHashMap<>();
        String whereExpression = searchQuerySupport.buildWhereExpression(criteria, schema, propertiesByName, params);

        String jpql = "SELECT COUNT(DISTINCT i) FROM SchemaInstance i WHERE i.schemaDefinition.id = :schemaId AND ("
                + whereExpression + ")";
        params.put("schemaId", schema.getId());

        Query query = entityManager.createQuery(jpql);
        params.forEach(query::setParameter);
        return (long) query.getSingleResult();
    }

    private InstanceResponse toResponse(SchemaDefinition schema, SchemaInstance instance) {
        List<InstancePropertyValue> values = instancePropertyValueRepository.findByInstance(instance);
        return new InstanceResponse(
                instance.getId(),
                schema.getInternalName(),
                instance.getCreatedDate(),
                instance.getLastUpdatedDate(),
                instance.getVersion(),
                instancePropertyValueMapper.toPropertyMap(values));
    }
}
