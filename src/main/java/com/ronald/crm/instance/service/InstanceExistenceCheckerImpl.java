package com.ronald.crm.instance.service;

import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.SchemaInstancesDeletedEvent;
import com.ronald.crm.instance.repository.InstanceAssociationRepository;
import com.ronald.crm.instance.repository.InstancePropertyValueRepository;
import com.ronald.crm.instance.repository.SchemaInstanceRepository;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.service.InstanceExistenceChecker;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class InstanceExistenceCheckerImpl implements InstanceExistenceChecker {

    private final SchemaInstanceRepository schemaInstanceRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;
    private final InstanceAssociationRepository instanceAssociationRepository;
    private final InstancePropertyValueMapper instancePropertyValueMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final EntityManager entityManager;

    @Override
    public boolean hasInstances(Long schemaDefinitionId) {
        return schemaInstanceRepository.existsBySchemaDefinition(
                entityManager.getReference(SchemaDefinition.class, schemaDefinitionId));
    }

    @Override
    public boolean hasPropertyValues(Long schemaPropertyId) {
        return instancePropertyValueRepository.existsByProperty(
                entityManager.getReference(SchemaProperty.class, schemaPropertyId));
    }

    @Override
    public boolean hasAssociationLinks(Long schemaAssociationId) {
        return instanceAssociationRepository.existsByAssociation(
                entityManager.getReference(SchemaAssociation.class, schemaAssociationId));
    }

    @Override
    public boolean hasEnumValueUsages(Long enumTypeDefinitionId, String itemValue) {
        return instancePropertyValueRepository.existsByEnumTypeDefinitionIdAndItemValue(enumTypeDefinitionId, itemValue);
    }

    @Override
    public void deleteAssociationLinks(Long schemaAssociationId) {
        instanceAssociationRepository.deleteByAssociation(
                entityManager.getReference(SchemaAssociation.class, schemaAssociationId));
    }

    @Override
    public void deleteInstancesForSchema(Long schemaDefinitionId) {
        SchemaDefinition schema = entityManager.getReference(SchemaDefinition.class, schemaDefinitionId);
        List<SchemaInstance> instances = schemaInstanceRepository.findBySchemaDefinition(schema);
        if (instances.isEmpty()) {
            return;
        }
        Map<Long, List<InstancePropertyValue>> valuesByInstanceId = instancePropertyValueRepository.findByInstanceIn(instances).stream()
                .collect(Collectors.groupingBy(value -> value.getInstance().getId()));
        Instant now = Instant.now();
        List<InstanceDeletedEvent> deletions = instances.stream()
                .map(instance -> new InstanceDeletedEvent(schema.getInternalName(), instance.getId(), now,
                        instancePropertyValueMapper.toPropertyMap(valuesByInstanceId.getOrDefault(instance.getId(), List.of()))))
                .toList();

        instanceAssociationRepository.deleteBySourceInstanceInOrTargetInstanceIn(instances, instances);
        instancePropertyValueRepository.deleteByInstanceIn(instances);
        schemaInstanceRepository.deleteAll(instances);
        eventPublisher.publishEvent(new SchemaInstancesDeletedEvent(schema.getInternalName(), deletions));
    }
}
