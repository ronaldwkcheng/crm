package com.ronald.crm.metadata.repository;

import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SchemaPropertyFormulaDependencyRepository extends JpaRepository<SchemaPropertyFormulaDependency, Long> {

    List<SchemaPropertyFormulaDependency> findByProperty(SchemaProperty property);

    /** Delete-guard: can {@code referencedProperty} be removed, or does some CALCULATED property still read it directly? */
    boolean existsByReferencedProperty(SchemaProperty referencedProperty);

    /** Delete-guard: can {@code referencedAssociation} be removed, or does some CALCULATED property still look across it? */
    boolean existsByReferencedAssociation(SchemaAssociation referencedAssociation);

    /** Delete-guard: can {@code farSideProperty} be removed, or does some CALCULATED property still read it across an association? */
    boolean existsByFarSideProperty(SchemaProperty farSideProperty);

    /** Recompute trigger: every CALCULATED property (anywhere) that reads {@code farSideProperty} across an association. */
    List<SchemaPropertyFormulaDependency> findByFarSideProperty(SchemaProperty farSideProperty);

    /** Recompute trigger: every CALCULATED property (anywhere) that looks across {@code referencedAssociation}. */
    List<SchemaPropertyFormulaDependency> findByReferencedAssociation(SchemaAssociation referencedAssociation);
}
