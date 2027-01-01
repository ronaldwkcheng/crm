package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after an existing {@code InstanceAssociation} link is removed and its transaction commits
 * (not when there was nothing to unlink); consumed by {@code CalculatedPropertyRecomputeListener} so a
 * CALCULATED property whose formula looks across this association is recomputed back to its unlinked
 * state (typically no value -- see {@code InstanceService#recomputeCalculatedProperties}) immediately,
 * rather than staying stuck at the last value the far side had while still linked.
 * {@code sourceInstanceId}/{@code targetInstanceId} are the actual DB source/target the removed
 * {@code InstanceAssociation} row had, already resolved for direction.
 */
public record InstanceAssociationUnlinkedEvent(String associationInternalName, Long sourceInstanceId, Long targetInstanceId,
                                                Instant occurredAt) {
}
