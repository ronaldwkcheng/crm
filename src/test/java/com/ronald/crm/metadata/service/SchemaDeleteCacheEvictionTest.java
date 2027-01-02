package com.ronald.crm.metadata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaAssociationResponse;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Not {@code @Transactional}: the eviction under test happens after a real commit. */
@SpringBootTest
class SchemaDeleteCacheEvictionTest {

    private static final String SCHEMA = "cache_schema_delete_test";
    private static final String OTHER_SCHEMA = "cache_schema_delete_other_test";
    private static final String PROPERTY = "notes";
    private static final String ASSOCIATION = "cache_schema_delete_assoc_test";
    private static final Pageable PAGE = PageRequest.of(0, 500);

    @Autowired
    private SchemaDefinitionService schemas;

    @Autowired
    private SchemaPropertyService properties;

    @Autowired
    private SchemaAssociationService associations;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void createSchemas() {
        deleteSchemas();
        createSchema();
        schemas.create(new SchemaDefinitionCreateRequest("Other", OTHER_SCHEMA, null, null));
        properties.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Notes", PROPERTY, null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        associations.create(new SchemaAssociationCreateRequest("Association", ASSOCIATION, null, null,
                SCHEMA, OTHER_SCHEMA, AssociationCardinality.ONE_TO_MANY, false, "others", null));
    }

    @AfterEach
    void deleteSchemas() {
        for (String schema : new String[] {SCHEMA, OTHER_SCHEMA}) {
            try {
                schemas.delete(schema, true);
            } catch (NotFoundException alreadyDeleted) {
                // Nothing to clean up.
            }
        }
    }

    @Test
    void aRecreatedSchemaDoesNotShowTheDeletedSchemasProperty() {
        properties.get(SCHEMA, PROPERTY);

        schemas.delete(SCHEMA, true);
        createSchema();

        assertThatThrownBy(() -> properties.get(SCHEMA, PROPERTY)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void readsMadeBeforeTheCommitDoNotStayInTheCache() {
        TransactionTemplate otherRequest = new TransactionTemplate(transactionManager);
        otherRequest.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            schemas.delete(SCHEMA, true);
            // Another request can't see the uncommitted delete yet, so it caches the old metadata again.
            otherRequest.executeWithoutResult(other -> readEverything());
        });

        assertThatThrownBy(() -> schemas.get(SCHEMA)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> properties.get(SCHEMA, PROPERTY)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> properties.list(SCHEMA)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> associations.get(ASSOCIATION)).isInstanceOf(NotFoundException.class);
        assertThat(schemas.list(PAGE).content()).noneMatch(schema -> schema.internalName().equals(SCHEMA));
        assertThat(associations.list(PAGE).content()).extracting(SchemaAssociationResponse::internalName).doesNotContain(ASSOCIATION);
    }

    private void readEverything() {
        schemas.get(SCHEMA);
        schemas.list(PAGE);
        properties.get(SCHEMA, PROPERTY);
        properties.list(SCHEMA);
        associations.get(ASSOCIATION);
        associations.list(PAGE);
    }

    private void createSchema() {
        schemas.create(new SchemaDefinitionCreateRequest("Schema", SCHEMA, null, null));
    }
}
