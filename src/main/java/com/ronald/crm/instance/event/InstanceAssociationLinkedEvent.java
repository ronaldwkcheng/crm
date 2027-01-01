package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after a new {@code InstanceAssociation} link is created and its transaction commits (not for
 * an idempotent re-link of an already-existing pair); consumed by
 * {@code CalculatedPropertyRecomputeListener} so a CALCULATED property whose formula looks across this
 * association gets recomputed as soon as the link itself appears, not only when the far-side property is
 * later edited. {@code sourceInstanceId}/{@code targetInstanceId} are the actual DB source/target of the
 * {@code InstanceAssociation} row, already resolved for direction.
 */
public record InstanceAssociationLinkedEvent(String associationInternalName, Long sourceInstanceId, Long targetInstanceId,
                                              Instant occurredAt) {
}
