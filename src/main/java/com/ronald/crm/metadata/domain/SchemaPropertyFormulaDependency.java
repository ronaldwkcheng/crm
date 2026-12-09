package com.ronald.crm.metadata.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * One declared input a {@code CALCULATED} property's formula reads: either another property on the
 * same schema ({@code dependencyType == PROPERTY}, via {@link #referencedProperty}), or a single
 * property read across a 1:1 {@link SchemaAssociation} ({@code dependencyType == ASSOCIATION}, via
 * {@link #referencedAssociation} and {@link #farSideProperty}). Declared explicitly at formula-save
 * time (not inferred from parsing the expression) so recompute triggers and delete-guards have a
 * reliable index to query, per {@link SchemaPropertyValidator}.
 */
@Getter
@Setter
@Entity
@Table(name = "schema_property_formula_dependency")
public class SchemaPropertyFormulaDependency extends BaseAuditableEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "property_id", nullable = false, updatable = false)
    private SchemaProperty property;

    @Enumerated(EnumType.STRING)
    @Column(name = "dependency_type", nullable = false, updatable = false)
    private FormulaDependencyType dependencyType;

    /** Set iff {@code dependencyType == PROPERTY}: another property on the same schema. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "referenced_property_id", updatable = false)
    private SchemaProperty referencedProperty;

    /** Set iff {@code dependencyType == ASSOCIATION}: the 1:1 association this formula looks across. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "referenced_association_id", updatable = false)
    private SchemaAssociation referencedAssociation;

    /** Set iff {@code dependencyType == ASSOCIATION}: the property read on the far side of {@link #referencedAssociation}. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "far_side_property_id", updatable = false)
    private SchemaProperty farSideProperty;
}
