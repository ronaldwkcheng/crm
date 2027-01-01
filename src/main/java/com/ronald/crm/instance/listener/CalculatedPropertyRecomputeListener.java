package com.ronald.crm.instance.listener;

import com.ronald.crm.instance.config.CalculatedPropertyRecomputeAsyncConfig;
import com.ronald.crm.instance.domain.InstanceAssociation;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.event.InstanceAssociationLinkedEvent;
import com.ronald.crm.instance.event.InstanceAssociationUnlinkedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.repository.InstanceAssociationRepository;
import com.ronald.crm.instance.repository.SchemaInstanceRepository;
import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import com.ronald.crm.metadata.repository.SchemaPropertyFormulaDependencyRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaAssociationService;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * When an instance property value changes, finds every CALCULATED property (on any schema) whose
 * formula declares that property as the far side of a 1:1 association dependency, and recomputes it
 * for whichever instance is currently linked to the one that just changed -- so a dependent
 * CALCULATED value stays correct without the far-side write needing to know who depends on it.
 * Separately, when the association link itself is created or removed
 * ({@code InstanceAssociationLinkedEvent}/{@code InstanceAssociationUnlinkedEvent}), recomputes every
 * CALCULATED property that looks across that association for whichever instance is on each side -- a
 * far-side value edit alone can't cover that, since linking/unlinking changes what a formula reads
 * without writing any property value itself.
 *
 * <p>Fires only {@link TransactionPhase#AFTER_COMMIT} (a rolled-back write never triggers a
 * recompute of data that was never actually persisted) and runs off the request thread via its own
 * bounded executor ({@link CalculatedPropertyRecomputeAsyncConfig}), mirroring the webhook dispatch
 * precedent ({@code WebhookEventListener}) -- except {@code @Async} is applied directly to this
 * listener method rather than to a separate downstream service, since
 * {@link InstanceService#recomputeCalculatedProperties} is itself a plain, independently reusable
 * synchronous operation.
 *
 * <p>This never fires {@code InstancePropertyValueChangedEvent} or {@code InstanceUpdatedEvent} for
 * the recomputed instance (see {@link InstanceService#recomputeCalculatedProperties}), so a
 * CALCULATED property's value changing -- whether from its own instance's write or a far-side
 * recompute like this one -- stays invisible to the webhook system, consistent with phase 3.
 *
 * <p>Runs in its own, brand-new transaction ({@code REQUIRES_NEW} -- {@code @TransactionalEventListener}
 * forbids any other propagation on the same method, since the triggering write's transaction has
 * already committed by the time this fires): the dependency lookup walks lazy associations on
 * {@link SchemaPropertyFormulaDependency} that need an open session to resolve, and the recompute
 * itself writes -- both need a real transaction on this async thread.
 *
 * <p>Recompute is best-effort per dependent: one dependent
 * failing (almost always {@link com.ronald.crm.common.exception.CalculatedPropertyEvaluationException},
 * e.g. a misconfigured formula) is logged and skipped rather than aborting the rest of the batch --
 * there is no request here to report the failure back to, and letting it propagate uncaught would
 * otherwise silently skip every other dependent still left in the same event's loop, not just the
 * broken one.
 */
@Component
@RequiredArgsConstructor
public class CalculatedPropertyRecomputeListener {

    private static final Logger log = LoggerFactory.getLogger(CalculatedPropertyRecomputeListener.class);

    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaAssociationService schemaAssociationService;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final SchemaInstanceRepository schemaInstanceRepository;
    private final SchemaPropertyFormulaDependencyRepository schemaPropertyFormulaDependencyRepository;
    private final InstanceAssociationRepository instanceAssociationRepository;
    private final InstanceService instanceService;

    @Async(CalculatedPropertyRecomputeAsyncConfig.EXECUTOR_BEAN_NAME)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        SchemaDefinition changedSchema = schemaDefinitionService.findByInternalNameOrThrow(event.schemaInternalName());
        SchemaProperty changedProperty = schemaPropertyRepository
                .findBySchemaDefinitionAndInternalName(changedSchema, event.propertyInternalName())
                .orElse(null);
        if (changedProperty == null) {
            return;
        }
        List<SchemaPropertyFormulaDependency> dependents = schemaPropertyFormulaDependencyRepository.findByFarSideProperty(changedProperty);
        if (dependents.isEmpty()) {
            return;
        }
        SchemaInstance changedInstance = schemaInstanceRepository.findBySchemaDefinitionAndId(changedSchema, event.instanceId()).orElse(null);
        if (changedInstance == null) {
            return;
        }
        for (SchemaPropertyFormulaDependency dependency : dependents) {
            try {
                recomputeDependent(changedSchema, changedInstance, dependency);
            } catch (RuntimeException ex) {
                log.warn("Calculated property recompute failed: property={}, triggeredBy={}.{}, instanceId={}: {}",
                        dependency.getProperty().getInternalName(), event.schemaInternalName(),
                        event.propertyInternalName(), event.instanceId(), ex.getMessage());
            }
        }
    }

    /**
     * When an {@code InstanceAssociation} link is created or removed, recomputes every CALCULATED
     * property (on either side) whose formula looks across that specific association -- the gap a
     * far-side property edit alone can't cover, since linking/unlinking changes what a formula reads
     * without writing any property value itself. Both link and unlink recompute the same way: the
     * formula is re-evaluated fresh against whatever is (or now isn't) linked, so unlinking naturally
     * produces no value again, the same as {@link InstanceService#recomputeCalculatedProperties}
     * already does for "dependency disappeared" in the property-value-changed case.
     */
    @Async(CalculatedPropertyRecomputeAsyncConfig.EXECUTOR_BEAN_NAME)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onAssociationLinked(InstanceAssociationLinkedEvent event) {
        recomputeAcrossAssociation(event.associationInternalName(), event.sourceInstanceId(), event.targetInstanceId());
    }

    @Async(CalculatedPropertyRecomputeAsyncConfig.EXECUTOR_BEAN_NAME)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onAssociationUnlinked(InstanceAssociationUnlinkedEvent event) {
        recomputeAcrossAssociation(event.associationInternalName(), event.sourceInstanceId(), event.targetInstanceId());
    }

    private void recomputeAcrossAssociation(String associationInternalName, Long sourceInstanceId, Long targetInstanceId) {
        SchemaAssociation association = schemaAssociationService.findByInternalNameOrThrow(associationInternalName);
        List<SchemaPropertyFormulaDependency> dependents = schemaPropertyFormulaDependencyRepository.findByReferencedAssociation(association);
        for (SchemaPropertyFormulaDependency dependency : dependents) {
            SchemaProperty calculatedProperty = dependency.getProperty();
            SchemaDefinition calculatedSchema = calculatedProperty.getSchemaDefinition();
            // calculatedSchema is exactly one side of this association (SchemaPropertyValidator
            // enforces that at formula-save time); recompute whichever instance is on that side.
            Long instanceIdToRecompute = association.getSourceSchema().getId().equals(calculatedSchema.getId())
                    ? sourceInstanceId : targetInstanceId;
            try {
                instanceService.recomputeCalculatedProperties(calculatedSchema.getInternalName(), instanceIdToRecompute);
            } catch (RuntimeException ex) {
                log.warn("Calculated property recompute failed: property={}, triggeredBy=association {}, instanceId={}: {}",
                        calculatedProperty.getInternalName(), associationInternalName, instanceIdToRecompute, ex.getMessage());
            }
        }
    }

    private void recomputeDependent(SchemaDefinition changedSchema, SchemaInstance changedInstance, SchemaPropertyFormulaDependency dependency) {
        SchemaProperty calculatedProperty = dependency.getProperty();
        SchemaAssociation association = dependency.getReferencedAssociation();

        // changedSchema is always the far side relative to calculatedProperty's own schema (see
        // SchemaPropertyValidator#resolveDependency), so it's exactly one side of this association;
        // the dependent instance to recompute is whatever is linked on the other side.
        Optional<SchemaInstance> dependentInstance = association.getSourceSchema().getId().equals(changedSchema.getId())
                ? instanceAssociationRepository.findByAssociationAndSourceInstance(association, changedInstance).map(InstanceAssociation::getTargetInstance)
                : instanceAssociationRepository.findByAssociationAndTargetInstance(association, changedInstance).map(InstanceAssociation::getSourceInstance);

        dependentInstance.ifPresent(instance -> instanceService.recomputeCalculatedProperties(
                calculatedProperty.getSchemaDefinition().getInternalName(), instance.getId()));
    }
}
