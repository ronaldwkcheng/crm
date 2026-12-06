package com.ronald.crm.instance.repository;

import com.ronald.crm.instance.domain.InstanceAssociation;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InstanceAssociationRepository extends JpaRepository<InstanceAssociation, Long> {

    Page<InstanceAssociation> findByAssociationAndSourceInstance(
            SchemaAssociation association, SchemaInstance sourceInstance, Pageable pageable);

    Page<InstanceAssociation> findByAssociationAndTargetInstance(
            SchemaAssociation association, SchemaInstance targetInstance, Pageable pageable);

    Optional<InstanceAssociation> findByAssociationAndSourceInstanceAndTargetInstance(
            SchemaAssociation association, SchemaInstance sourceInstance, SchemaInstance targetInstance);

    boolean existsByAssociation(SchemaAssociation association);

    void deleteByAssociation(SchemaAssociation association);

    boolean existsBySourceInstanceOrTargetInstance(SchemaInstance sourceInstance, SchemaInstance targetInstance);

    long countByAssociationAndSourceInstance(SchemaAssociation association, SchemaInstance sourceInstance);

    long countByAssociationAndTargetInstance(SchemaAssociation association, SchemaInstance targetInstance);
}
