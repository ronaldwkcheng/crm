package com.ronald.crm.metadata.assembler;

import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionResponse;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionUpdateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyResponse;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SchemaDefinitionAssembler {

    private final SchemaPropertyAssembler schemaPropertyAssembler;

    public SchemaDefinition toEntity(SchemaDefinitionCreateRequest request) {
        if (request == null) {
            return null;
        }
        SchemaDefinition schema = new SchemaDefinition();
        schema.setDisplayName(request.displayName());
        schema.setInternalName(request.internalName());
        schema.setSummary(request.summary());
        schema.setDescription(request.description());
        return schema;
    }

    public void updateEntity(SchemaDefinition schema, SchemaDefinitionUpdateRequest request) {
        if (schema == null || request == null) {
            return;
        }
        schema.setDisplayName(request.displayName());
        schema.setSummary(request.summary());
        schema.setDescription(request.description());
    }

    public SchemaDefinitionResponse toResponse(SchemaDefinition schema) {
        if (schema == null) {
            return null;
        }
        List<SchemaProperty> propertiesOrEmpty = schema.getProperties() != null ? schema.getProperties() : List.of();
        List<SchemaPropertyResponse> properties = propertiesOrEmpty.stream()
                .filter(Objects::nonNull)
                .map(schemaPropertyAssembler::toResponse)
                .toList();
        return new SchemaDefinitionResponse(
                schema.getId(),
                schema.getDisplayName(),
                schema.getInternalName(),
                schema.getSummary(),
                schema.getDescription(),
                schema.getCreatedDate(),
                schema.getLastUpdatedDate(),
                schema.getVersion(),
                properties);
    }
}
