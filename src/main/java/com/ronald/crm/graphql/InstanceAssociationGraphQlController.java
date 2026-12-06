package com.ronald.crm.graphql;

import com.ronald.crm.graphql.dto.PageDto;
import com.ronald.crm.instance.service.InstanceAssociationService;
import com.ronald.crm.instance.web.dto.AssociationDirection;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

@Controller
@RequiredArgsConstructor
public class InstanceAssociationGraphQlController {

    private final InstanceAssociationService instanceAssociationService;

    @QueryMapping
    public PageDto<InstanceResponse> linkedInstances(@Argument String schemaInternalName, @Argument Long id,
                                                      @Argument String associationInternalName,
                                                      @Argument AssociationDirection direction,
                                                      @Argument int page, @Argument int size) {
        return PageDto.of(instanceAssociationService.listLinked(
                schemaInternalName, id, associationInternalName, PageRequest.of(page, size), direction));
    }

    @MutationMapping
    public boolean linkInstances(@Argument String schemaInternalName, @Argument Long id,
                                  @Argument String associationInternalName, @Argument Long targetInstanceId,
                                  @Argument AssociationDirection direction) {
        instanceAssociationService.link(schemaInternalName, id, associationInternalName, targetInstanceId, direction);
        return true;
    }

    @MutationMapping
    public boolean unlinkInstances(@Argument String schemaInternalName, @Argument Long id,
                                    @Argument String associationInternalName, @Argument Long targetInstanceId,
                                    @Argument AssociationDirection direction) {
        instanceAssociationService.unlink(schemaInternalName, id, associationInternalName, targetInstanceId, direction);
        return true;
    }
}
