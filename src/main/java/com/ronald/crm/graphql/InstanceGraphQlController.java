package com.ronald.crm.graphql;

import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.graphql.dto.PageDto;
import com.ronald.crm.graphql.dto.SearchCriteriaInput;
import com.ronald.crm.instance.service.InstanceQueryService;
import com.ronald.crm.instance.service.InstanceReportingService;
import com.ronald.crm.instance.service.InstanceSearchService;
import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceFilter;
import com.ronald.crm.instance.web.dto.InstanceQueryRequest;
import com.ronald.crm.instance.web.dto.InstanceReportRequest;
import com.ronald.crm.instance.web.dto.InstanceReportRow;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import com.ronald.crm.instance.web.dto.InstanceSearchRequest;
import com.ronald.crm.instance.web.dto.InstanceSort;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

@Controller
@RequiredArgsConstructor
public class InstanceGraphQlController {

    private final InstanceService instanceService;
    private final InstanceQueryService instanceQueryService;
    private final InstanceReportingService instanceReportingService;
    private final InstanceSearchService instanceSearchService;

    @QueryMapping
    public InstanceResponse instance(@Argument String schemaInternalName, @Argument Long id) {
        return instanceService.get(schemaInternalName, id);
    }

    @QueryMapping
    public PageDto<InstanceResponse> instances(@Argument String schemaInternalName, @Argument int page, @Argument int size) {
        return PageDto.of(instanceService.list(schemaInternalName, PageRequest.of(page, size)));
    }

    @QueryMapping
    public PageDto<InstanceResponse> searchInstances(@Argument String schemaInternalName, @Argument List<InstanceFilter> filters,
                                                      @Argument List<InstanceSort> sort, @Argument int page, @Argument int size) {
        InstanceQueryRequest request = new InstanceQueryRequest(filters, sort, page, size);
        return PageDto.of(instanceQueryService.query(schemaInternalName, request));
    }

    @QueryMapping
    public PageDto<InstanceResponse> searchInstancesByCriteria(@Argument String schemaInternalName, @Argument SearchCriteriaInput criteria,
                                                                @Argument List<InstanceSort> sort, @Argument int page, @Argument int size) {
        InstanceSearchRequest request = new InstanceSearchRequest(toSearchCriteria(criteria), sort, page, size);
        return PageDto.of(instanceSearchService.search(schemaInternalName, request));
    }

    @QueryMapping
    public List<InstanceReportRow> instanceReport(@Argument String schemaInternalName, @Argument InstanceReportRequest input) {
        return instanceReportingService.report(schemaInternalName, input);
    }

    private SearchCriteria toSearchCriteria(SearchCriteriaInput input) {
        return switch (input.type()) {
            case CONDITION -> {
                if (input.property() == null || input.comparisonOperator() == null) {
                    throw new ValidationException(
                            "A CONDITION criteria node requires both 'property' and 'comparisonOperator'");
                }
                yield new PropertyCondition(input.property(), input.comparisonOperator(), input.value());
            }
            case GROUP -> {
                if (input.logicalOperator() == null || input.children() == null || input.children().isEmpty()) {
                    throw new ValidationException(
                            "A GROUP criteria node requires 'logicalOperator' and at least one child");
                }
                yield new CompositeCondition(input.logicalOperator(),
                        input.children().stream().map(this::toSearchCriteria).toList());
            }
        };
    }

    @MutationMapping
    public InstanceResponse createInstance(@Argument String schemaInternalName, @Argument Map<String, Object> properties) {
        return instanceService.create(schemaInternalName, new InstanceCreateRequest(properties));
    }

    @MutationMapping
    public InstanceResponse updateInstance(@Argument String schemaInternalName, @Argument Long id,
                                            @Argument Map<String, Object> properties, @Argument Long version) {
        return instanceService.update(schemaInternalName, id, new InstanceUpdateRequest(properties, version));
    }

    @MutationMapping
    public boolean deleteInstance(@Argument String schemaInternalName, @Argument Long id, @Argument boolean cascade) {
        instanceService.delete(schemaInternalName, id, cascade);
        return true;
    }
}
