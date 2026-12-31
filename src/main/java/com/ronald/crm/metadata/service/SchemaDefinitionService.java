package com.ronald.crm.metadata.service;

import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.common.exception.ConflictException;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.metadata.assembler.SchemaDefinitionAssembler;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.event.SchemaDeletedEvent;
import com.ronald.crm.metadata.repository.SchemaAssociationRepository;
import com.ronald.crm.metadata.repository.SchemaDefinitionRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyFormulaDependencyRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.validator.SchemaDefinitionValidator;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionResponse;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionUpdateRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class SchemaDefinitionService {

    private final SchemaDefinitionRepository schemaDefinitionRepository;
    private final SchemaAssociationRepository schemaAssociationRepository;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final SchemaPropertyFormulaDependencyRepository schemaPropertyFormulaDependencyRepository;
    private final InstanceExistenceChecker instanceExistenceChecker;
    private final CacheManager cacheManager;
    private final SchemaDefinitionValidator schemaDefinitionValidator;
    private final SchemaDefinitionAssembler schemaDefinitionAssembler;
    private final ApplicationEventPublisher eventPublisher;

    @Caching(
            put = @CachePut(cacheNames = CacheNames.SCHEMAS, key = "#result.internalName()"),
            evict = @CacheEvict(cacheNames = CacheNames.SCHEMA_LISTS, allEntries = true))
    public SchemaDefinitionResponse create(SchemaDefinitionCreateRequest request) {
        schemaDefinitionValidator.validateCreate(request);
        SchemaDefinition schema = schemaDefinitionAssembler.toEntity(request);
        return schemaDefinitionAssembler.toResponse(schemaDefinitionRepository.save(schema));
    }

    @Cacheable(cacheNames = CacheNames.SCHEMAS, key = "#internalName")
    @Transactional(readOnly = true)
    public SchemaDefinitionResponse get(String internalName) {
        return schemaDefinitionAssembler.toResponse(findByInternalNameOrThrow(internalName));
    }

    @Cacheable(cacheNames = CacheNames.SCHEMA_LISTS, key = "#pageable")
    @Transactional(readOnly = true)
    public Page<SchemaDefinitionResponse> list(Pageable pageable) {
        return schemaDefinitionRepository.findAll(pageable).map(schemaDefinitionAssembler::toResponse);
    }

    @Caching(
            put = @CachePut(cacheNames = CacheNames.SCHEMAS, key = "#internalName"),
            evict = @CacheEvict(cacheNames = CacheNames.SCHEMA_LISTS, allEntries = true))
    public SchemaDefinitionResponse update(String internalName, SchemaDefinitionUpdateRequest request) {
        SchemaDefinition schema = findByInternalNameOrThrow(internalName);
        schemaDefinitionValidator.validateVersion(schema, request.version());
        schemaDefinitionAssembler.updateEntity(schema, request);
        return schemaDefinitionAssembler.toResponse(schemaDefinitionRepository.saveAndFlush(schema));
    }

    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.SCHEMAS, key = "#internalName"),
            @CacheEvict(cacheNames = CacheNames.SCHEMA_LISTS, allEntries = true),
            // Cascade-deletes this schema's properties, so their cached list goes with it. Individual
            // cached property lookups (by schema+property key) are left to expire via the cache TTL.
            @CacheEvict(cacheNames = CacheNames.SCHEMA_PROPERTY_LISTS, key = "#internalName")
    })
    public void delete(String internalName, boolean cascade) {
        SchemaDefinition schema = findByInternalNameOrThrow(internalName);
        schemaDefinitionValidator.validateDelete(schema, cascade);
        if (cascade) {
            List<SchemaAssociation> associations =
                    schemaAssociationRepository.findBySourceSchemaOrTargetSchema(schema, schema);
            List<SchemaProperty> ownProperties = schemaPropertyRepository.findBySchemaDefinition(schema);

            // farSideProperty dependencies are always cross-schema by construction (see
            // SchemaPropertyValidator#resolveDependency: farSideProperty is always resolved on the
            // *other* side of the association from the CALCULATED property declaring it), so a
            // DIFFERENT, undeleted schema's CALCULATED property still depending on one of this
            // schema's own properties always blocks the delete -- this can be checked up front.
            for (SchemaProperty property : ownProperties) {
                if (schemaPropertyFormulaDependencyRepository.existsByFarSideProperty(property)) {
                    throw new ConflictException("Cannot delete schema '" + internalName + "' while property '"
                            + property.getInternalName() + "' is still referenced by a CALCULATED property's formula dependency on another schema");
                }
            }

            associations.forEach(association -> instanceExistenceChecker.deleteAssociationLinks(association.getId()));
            instanceExistenceChecker.deleteInstancesForSchema(schema.getId());

            // Every formula dependency declared by one of this schema's own CALCULATED properties is
            // cleared by explicit delete, rather than relying on ordering between these properties in a
            // single deleteAll batch below: such a dependency can reference a *sibling* property (a
            // same-schema PROPERTY dependency) or one of this schema's own associations (an ASSOCIATION
            // dependency on an association connecting back to this same schema), either of which would
            // otherwise still carry a dangling FK into schema_property_formula_dependency when that
            // sibling property or association is deleted next.
            for (SchemaProperty property : ownProperties) {
                if (property.getPropertyType() == PropertyType.CALCULATED) {
                    schemaPropertyFormulaDependencyRepository.deleteAll(schemaPropertyFormulaDependencyRepository.findByProperty(property));
                }
            }
            schemaPropertyRepository.deleteAll(ownProperties);

            // Checked only now, after this schema's own (possibly self-referencing) formula
            // dependencies are already gone: whatever still references one of these associations at
            // this point belongs to a DIFFERENT, undeleted schema's CALCULATED property.
            for (SchemaAssociation association : associations) {
                if (schemaPropertyFormulaDependencyRepository.existsByReferencedAssociation(association)) {
                    throw new ConflictException("Cannot delete schema '" + internalName + "' while association '"
                            + association.getInternalName() + "' is still referenced by a CALCULATED property's formula dependency on another schema");
                }
            }
            if (!associations.isEmpty()) {
                schemaAssociationRepository.deleteAll(associations);
                evictCache(CacheNames.ASSOCIATIONS);
                evictCache(CacheNames.ASSOCIATION_LISTS);
            }
        }
        schemaDefinitionRepository.delete(schema);
        eventPublisher.publishEvent(new SchemaDeletedEvent(internalName));
    }

    private void evictCache(String cacheName) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache != null) {
            cache.clear();
        }
    }

    public SchemaDefinition findByInternalNameOrThrow(String internalName) {
        return schemaDefinitionRepository.findByInternalName(internalName)
                .orElseThrow(() -> new NotFoundException("Schema not found: " + internalName));
    }
}
