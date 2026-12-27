package com.ronald.crm.instance.service;

import com.ronald.crm.common.exception.CalculatedPropertyEvaluationException;
import com.ronald.crm.common.exception.ConflictException;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.instance.domain.InstanceAssociation;
import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.event.InstanceCreatedEvent;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.event.InstanceUpdatedEvent;
import com.ronald.crm.instance.repository.InstanceAssociationRepository;
import com.ronald.crm.instance.repository.InstancePropertyValueRepository;
import com.ronald.crm.instance.repository.SchemaInstanceRepository;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class InstanceService {

    private final SchemaInstanceRepository schemaInstanceRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;
    private final InstanceAssociationRepository instanceAssociationRepository;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final SchemaDefinitionService schemaDefinitionService;
    private final InstanceValidationService instanceValidationService;
    private final InstancePropertyValueMapper instancePropertyValueMapper;
    private final PropertyValueCodec propertyValueCodec;
    private final FormulaEvaluationService formulaEvaluationService;
    private final ApplicationEventPublisher eventPublisher;
    private final EntityManager entityManager;

    public InstanceResponse create(String schemaInternalName, InstanceCreateRequest request) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        List<SchemaProperty> properties = schemaPropertyRepository.findBySchemaDefinition(schema);

        SchemaInstance instance = new SchemaInstance();
        instance.setSchemaDefinition(schema);
        instance = schemaInstanceRepository.save(instance);

        List<InstancePropertyValue> values = instanceValidationService.validateAndBuildValues(
                schema, properties, instance, request.properties(), true);
        instancePropertyValueRepository.saveAll(values);
        instancePropertyValueRepository.flush();

        List<InstancePropertyValue> computedValues = computeCalculatedProperties(instance, properties);
        instancePropertyValueRepository.saveAll(computedValues);

        eventPublisher.publishEvent(new InstanceCreatedEvent(schema.getInternalName(), instance.getId(), Instant.now(), List.of()));
        List<InstancePropertyValue> allValues = new ArrayList<>(values);
        allValues.addAll(computedValues);
        return toResponse(schema, instance, allValues);
    }

    @Transactional(readOnly = true)
    public InstanceResponse get(String schemaInternalName, Long id) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        SchemaInstance instance = findOrThrow(schema, id);
        List<InstancePropertyValue> values = instancePropertyValueRepository.findByInstance(instance);
        return toResponse(schema, instance, values);
    }

    @Transactional(readOnly = true)
    public Page<InstanceResponse> list(String schemaInternalName, Pageable pageable) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        Page<SchemaInstance> page = schemaInstanceRepository.findBySchemaDefinition(schema, pageable);
        return page.map(instance -> {
            List<InstancePropertyValue> values = instancePropertyValueRepository.findByInstance(instance);
            return toResponse(schema, instance, values);
        });
    }

    public InstanceResponse update(String schemaInternalName, Long id, InstanceUpdateRequest request) {
        return update(schemaInternalName, id, request, List.of());
    }

    /**
     * {@code workflowChain} lets {@code WorkflowActionExecutor} tag the resulting instance events with
     * the ordered ids of every {@code WorkflowDefinition} that led to this write (its own id appended
     * to whatever chain the triggering event already carried), so {@code WorkflowEventListener}'s
     * chain-depth and cycle guards can tell a workflow-caused write apart from a direct API update
     * (empty chain, via the no-arg overload above). Every other caller must use the overload above,
     * not this one directly.
     */
    public InstanceResponse update(String schemaInternalName, Long id, InstanceUpdateRequest request, List<Long> workflowChain) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        SchemaInstance instance = findOrThrow(schema, id);
        if (!instance.getVersion().equals(request.version())) {
            throw new ObjectOptimisticLockingFailureException(SchemaInstance.class, instance.getId());
        }
        // Only sibling InstancePropertyValue rows change below, not any column on schema_instance itself,
        // so Hibernate's dirty-checking would never bump this entity's own @Version without this explicit,
        // atomically-guarded bump (the version match in the WHERE clause is the real concurrency check).
        Instant now = Instant.now();
        if (schemaInstanceRepository.bumpVersion(instance.getId(), request.version(), now) == 0) {
            throw new ObjectOptimisticLockingFailureException(SchemaInstance.class, instance.getId());
        }
        // The bulk update above bypassed the persistence context, so Hibernate's cached snapshot of
        // `instance` is now stale. Detach it before mutating its fields by hand, otherwise a later
        // flush could dirty-check against the stale snapshot and raise a spurious lock conflict.
        entityManager.detach(instance);
        instance.setVersion(request.version() + 1);
        instance.setLastUpdatedDate(now);
        List<SchemaProperty> properties = schemaPropertyRepository.findBySchemaDefinition(schema);
        List<SchemaProperty> calculatedProperties = properties.stream()
                .filter(property -> property.getPropertyType() == PropertyType.CALCULATED)
                .toList();

        // Snapshot the touched properties' prior values before they're overwritten, so the
        // PROPERTY_VALUE_CHANGED webhook event can report an accurate oldValue -> newValue diff.
        Map<String, String> oldEncodedByProperty = instancePropertyValueRepository.findByInstance(instance).stream()
                .filter(v -> request.properties().containsKey(v.getProperty().getInternalName()))
                .collect(Collectors.toMap(v -> v.getProperty().getInternalName(), InstancePropertyValue::getValue));

        List<InstancePropertyValue> newValues = instanceValidationService.validateAndBuildValues(
                schema, properties, instance, request.properties(), false);

        Map<String, SchemaProperty> byInternalName = properties.stream()
                .collect(Collectors.toMap(SchemaProperty::getInternalName, p -> p));
        for (String propertyName : request.properties().keySet()) {
            SchemaProperty property = byInternalName.get(propertyName);
            if (property != null) {
                instancePropertyValueRepository.deleteByInstanceAndProperty(instance, property);
            }
        }
        // Every CALCULATED property is unconditionally recomputed below, regardless of which
        // properties this request actually touched, so its stale materialized row is always cleared
        // first rather than only when one of its declared dependencies was among them.
        if (!calculatedProperties.isEmpty()) {
            instancePropertyValueRepository.deleteByInstanceAndPropertyIn(instance, calculatedProperties);
        }
        instancePropertyValueRepository.flush();
        instancePropertyValueRepository.saveAll(newValues);
        instancePropertyValueRepository.flush();

        List<InstancePropertyValue> computedValues = computeCalculatedProperties(instance, properties);
        instancePropertyValueRepository.saveAll(computedValues);

        // computedValues deliberately never enters this diff: a CALCULATED property's value must
        // never fire PROPERTY_VALUE_CHANGED (see FormulaEvaluationService javadoc).
        Map<String, String> newEncodedByProperty = newValues.stream()
                .collect(Collectors.toMap(v -> v.getProperty().getInternalName(), InstancePropertyValue::getValue));
        publishPropertyValueChangedEvents(schema, instance.getId(), byInternalName, oldEncodedByProperty, newEncodedByProperty, now, workflowChain);
        eventPublisher.publishEvent(new InstanceUpdatedEvent(schema.getInternalName(), instance.getId(), now, workflowChain));

        List<InstancePropertyValue> allValues = instancePropertyValueRepository.findByInstance(instance);
        return toResponse(schema, instance, allValues);
    }

    /**
     * Recomputes and re-materializes every CALCULATED property for one instance, without bumping its
     * version/lastUpdatedDate or publishing any instance-level event -- used by
     * {@code CalculatedPropertyRecomputeListener} when a far-side association dependency's value
     * changes, so the change propagates to whatever instance currently depends on it without that
     * write needing to know anything about who depends on it. Like the compute step inside
     * {@link #update}, a formula that no longer evaluates to a value (e.g. the association was
     * unlinked in the meantime) clears any stale materialized row rather than leaving it in place.
     *
     * <p>{@code REQUIRES_NEW} (overriding the class-level default) is deliberate, not just the usual
     * join-or-create choice: the listener loops over every dependent of one far-side change inside a
     * single ambient transaction, and Spring's transaction advice marks that whole ambient transaction
     * rollback-only the instant any method sharing it throws -- catching the exception afterward in the
     * loop does not undo that. Without its own transaction here, one dependent's formula failing would
     * silently roll back every other dependent already recomputed successfully in the same batch
     * ({@code UnexpectedRollbackException} when the listener's own transaction then tries to commit).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recomputeCalculatedProperties(String schemaInternalName, Long instanceId) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        SchemaInstance instance = findOrThrow(schema, instanceId);
        List<SchemaProperty> properties = schemaPropertyRepository.findBySchemaDefinition(schema);
        List<SchemaProperty> calculatedProperties = properties.stream()
                .filter(property -> property.getPropertyType() == PropertyType.CALCULATED)
                .toList();
        if (calculatedProperties.isEmpty()) {
            return;
        }
        instancePropertyValueRepository.deleteByInstanceAndPropertyIn(instance, calculatedProperties);
        instancePropertyValueRepository.flush();
        List<InstancePropertyValue> computedValues = computeCalculatedProperties(instance, properties);
        instancePropertyValueRepository.saveAll(computedValues);
    }

    /**
     * Computes every CALCULATED property in {@code properties} for {@code instance} and returns the
     * resulting (not-yet-persisted) rows, skipping a property whose formula evaluates to {@code null}
     * (an absent dependency value or unlinked association) rather than materializing one -- consistent
     * with every other optional property, where "no value" means no {@link InstancePropertyValue} row.
     * Callers must have already flushed any pending direct-write changes, since the current value of
     * every (non-CALCULATED) property is read fresh from the database here.
     */
    private List<InstancePropertyValue> computeCalculatedProperties(SchemaInstance instance, List<SchemaProperty> properties) {
        List<SchemaProperty> calculatedProperties = properties.stream()
                .filter(property -> property.getPropertyType() == PropertyType.CALCULATED)
                .toList();
        if (calculatedProperties.isEmpty()) {
            return List.of();
        }
        Map<String, Object> currentValues = instancePropertyValueRepository.findByInstance(instance).stream()
                .collect(Collectors.toMap(v -> v.getProperty().getInternalName(),
                        v -> propertyValueCodec.decode(v.getProperty(), v.getValue())));

        List<InstancePropertyValue> computed = new ArrayList<>();
        for (SchemaProperty property : calculatedProperties) {
            Object result;
            try {
                result = formulaEvaluationService.evaluate(property, currentValues::get,
                        (associationInternalName, farSidePropertyInternalName) ->
                                lookupAssociationDependencyValue(instance, property, associationInternalName, farSidePropertyInternalName));
            } catch (RuntimeException ex) {
                // Deliberately broad: a SpEL method call's target exception propagates here unwrapped
                // (ReflectiveMethodExecutor does not re-wrap it as an EvaluationException in this Spring
                // version), so this is the only place that reliably sees every formula-evaluation
                // failure -- most commonly FormulaRoot#prop/assocProp rejecting a read that isn't
                // declared in formulaDependencies (never caught at creation time, since
                // formulaExpression is only syntax-checked, not evaluated, then), but also a type
                // mismatch, a null the formula didn't guard against, or a genuine SpEL parse/evaluation
                // error.
                throw new CalculatedPropertyEvaluationException(
                        "calculated property '" + property.getInternalName() + "' failed to evaluate its formula: "
                                + ex.getMessage() + " -- common causes: the formula reads a property or "
                                + "association that isn't declared in its formulaDependencies, or it doesn't guard "
                                + "against a null value. formulaDependencies/formulaExpression are immutable after "
                                + "creation, so fixing this requires deleting and recreating the property.",
                        ex);
            }
            if (result == null) {
                continue;
            }
            InstancePropertyValue value = new InstancePropertyValue();
            value.setInstance(instance);
            value.setProperty(property);
            value.setValue(propertyValueCodec.encodeCalculatedResult(property, result));
            computed.add(value);
        }
        return computed;
    }

    /** Resolves one {@code assocProp(association, farSideProperty)} lookup for {@link #computeCalculatedProperties}. */
    private Object lookupAssociationDependencyValue(SchemaInstance instance, SchemaProperty calculatedProperty,
                                                      String associationInternalName, String farSidePropertyInternalName) {
        SchemaPropertyFormulaDependency dependency = calculatedProperty.getFormulaDependencies().stream()
                .filter(d -> d.getDependencyType() == FormulaDependencyType.ASSOCIATION
                        && d.getReferencedAssociation().getInternalName().equals(associationInternalName)
                        && d.getFarSideProperty().getInternalName().equals(farSidePropertyInternalName))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("declared association dependency not found on property '"
                        + calculatedProperty.getInternalName() + "': " + associationInternalName + "." + farSidePropertyInternalName));
        SchemaAssociation association = dependency.getReferencedAssociation();
        SchemaProperty farSideProperty = dependency.getFarSideProperty();
        SchemaDefinition instanceSchema = instance.getSchemaDefinition();

        Optional<SchemaInstance> counterpart = association.getSourceSchema().getId().equals(instanceSchema.getId())
                ? instanceAssociationRepository.findByAssociationAndSourceInstance(association, instance).map(InstanceAssociation::getTargetInstance)
                : instanceAssociationRepository.findByAssociationAndTargetInstance(association, instance).map(InstanceAssociation::getSourceInstance);

        return counterpart
                .flatMap(c -> instancePropertyValueRepository.findByInstanceAndProperty(c, farSideProperty))
                .map(v -> propertyValueCodec.decode(farSideProperty, v.getValue()))
                .orElse(null);
    }

    private void publishPropertyValueChangedEvents(SchemaDefinition schema, Long instanceId, Map<String, SchemaProperty> byInternalName,
                                                     Map<String, String> oldEncodedByProperty, Map<String, String> newEncodedByProperty,
                                                     Instant occurredAt, List<Long> workflowChain) {
        Set<String> touchedProperties = new HashSet<>(oldEncodedByProperty.keySet());
        touchedProperties.addAll(newEncodedByProperty.keySet());
        for (String propertyName : touchedProperties) {
            String oldEncoded = oldEncodedByProperty.get(propertyName);
            String newEncoded = newEncodedByProperty.get(propertyName);
            if (Objects.equals(oldEncoded, newEncoded)) {
                continue;
            }
            SchemaProperty property = byInternalName.get(propertyName);
            Object oldValue = oldEncoded == null ? null : propertyValueCodec.decode(property, oldEncoded);
            Object newValue = newEncoded == null ? null : propertyValueCodec.decode(property, newEncoded);
            eventPublisher.publishEvent(new InstancePropertyValueChangedEvent(
                    schema.getInternalName(), instanceId, propertyName, oldValue, newValue, occurredAt, workflowChain));
        }
    }

    public void delete(String schemaInternalName, Long id, boolean cascade) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        SchemaInstance instance = findOrThrow(schema, id);
        if (cascade) {
            instanceAssociationRepository.deleteBySourceInstanceOrTargetInstance(instance, instance);
        } else if (instanceAssociationRepository.existsBySourceInstanceOrTargetInstance(instance, instance)) {
            throw new ConflictException(
                    "Cannot delete instance " + id + " while associations link to it (pass cascade=true to remove them first)");
        }
        Map<String, String> propertyValuesAtDeletion = instancePropertyValueRepository.findByInstance(instance).stream()
                .collect(Collectors.toMap(v -> v.getProperty().getInternalName(), InstancePropertyValue::getValue));
        instancePropertyValueRepository.deleteByInstance(instance);
        schemaInstanceRepository.delete(instance);
        eventPublisher.publishEvent(new InstanceDeletedEvent(schema.getInternalName(), id, Instant.now(), List.of(), propertyValuesAtDeletion));
    }

    private SchemaInstance findOrThrow(SchemaDefinition schema, Long id) {
        return schemaInstanceRepository.findBySchemaDefinitionAndId(schema, id)
                .orElseThrow(() -> new NotFoundException(
                        "Instance not found on schema '" + schema.getInternalName() + "': " + id));
    }

    private InstanceResponse toResponse(SchemaDefinition schema, SchemaInstance instance, List<InstancePropertyValue> values) {
        return new InstanceResponse(
                instance.getId(),
                schema.getInternalName(),
                instance.getCreatedDate(),
                instance.getLastUpdatedDate(),
                instance.getVersion(),
                instancePropertyValueMapper.toPropertyMap(values));
    }
}
