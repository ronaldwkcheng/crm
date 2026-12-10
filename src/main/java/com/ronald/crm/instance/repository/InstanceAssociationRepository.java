package com.ronald.crm.instance.repository;

import com.ronald.crm.instance.domain.InstanceAssociation;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InstanceAssociationRepository extends JpaRepository<InstanceAssociation, Long> {

    Page<InstanceAssociation> findByAssociationAndSourceInstance(
            SchemaAssociation association, SchemaInstance sourceInstance, Pageable pageable);

    Page<InstanceAssociation> findByAssociationAndTargetInstance(
            SchemaAssociation association, SchemaInstance targetInstance, Pageable pageable);

    /** Single-row lookup for a formula's {@code assocProp(..)} scalar read across a 1:1 association. */
    Optional<InstanceAssociation> findByAssociationAndSourceInstance(SchemaAssociation association, SchemaInstance sourceInstance);

    /** Single-row lookup for a formula's {@code assocProp(..)} scalar read across a 1:1 association. */
    Optional<InstanceAssociation> findByAssociationAndTargetInstance(SchemaAssociation association, SchemaInstance targetInstance);

    Optional<InstanceAssociation> findByAssociationAndSourceInstanceAndTargetInstance(
            SchemaAssociation association, SchemaInstance sourceInstance, SchemaInstance targetInstance);

    boolean existsByAssociation(SchemaAssociation association);

    void deleteByAssociation(SchemaAssociation association);

    boolean existsBySourceInstanceOrTargetInstance(SchemaInstance sourceInstance, SchemaInstance targetInstance);

    /** Force-delete path: removes every link touching this instance ahead of deleting it. */
    void deleteBySourceInstanceOrTargetInstance(SchemaInstance sourceInstance, SchemaInstance targetInstance);

    /** Force-delete path: removes every link touching any of these instances ahead of deleting them. */
    void deleteBySourceInstanceInOrTargetInstanceIn(List<SchemaInstance> sourceInstances, List<SchemaInstance> targetInstances);

    long countByAssociationAndSourceInstance(SchemaAssociation association, SchemaInstance sourceInstance);

    long countByAssociationAndTargetInstance(SchemaAssociation association, SchemaInstance targetInstance);
}
