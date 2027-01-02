# CRM

A metadata-driven CRM backend, built the way Salesforce and HubSpot model their object
systems: **schemas, properties, property types and associations are themselves data**,
configured through an API, not hard-coded Java classes. End users then create and query
**instances** of those schemas (actual records) through a second, generic API that works
for any schema without writing new code per object type. Both the metadata and instance
APIs are exposed twice, over the same service layer: as **REST** (`/api/...`) and as
**GraphQL** (`/graphql`).

A **Customer** schema (firstName, lastName, birthDate, email, address, phone) ships
pre-seeded via Liquibase as the reference example, the way Salesforce ships
Account/Contact out of the box.

## Tech stack

- Java 25, Spring Boot 4.1.2 (Web MVC, Data JPA, Validation, Cache, GraphQL)
- H2 (file-based), Liquibase for schema migrations and seed data
- Caffeine (via Spring Cache) for the metadata layer
- springdoc-openapi for Swagger UI; GraphiQL for the GraphQL API
- JUnit 5, AssertJ, MockMvc

## Getting started

```bash
./gradlew bootRun
```

- REST API base URL: `http://localhost:8080`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI spec: `http://localhost:8080/v3/api-docs`
- GraphQL endpoint: `http://localhost:8080/graphql`
- GraphiQL (interactive GraphQL IDE): `http://localhost:8080/graphiql`
- H2 console: `http://localhost:8080/h2-console` (JDBC URL `jdbc:h2:file:./data/crmdb`, user `sa`, no password)

Data is stored in `./data` and survives restarts. The tests use the same database, so stop the app
before running them. To start over, stop the app and delete the `data/crmdb*` files: the next start
creates a new database with just the Customer schema.

```bash
./gradlew test       # run the test suite
./gradlew build      # compile, test, package
```

## Domain model

### Metadata (the configuration)

| Concept | What it is |
|---|---|
| **SchemaDefinition** | An object type, e.g. "Customer" (displayName, internalName, summary, description) |
| **SchemaProperty** | A field on a schema (displayName, internalName, summary, description, propertyType, visibility, required, currencyCode; plus `resultType`/`formulaExpression`/`formulaDependencies` for `CALCULATED` properties — see [Calculated properties](#calculated-properties)) |
| **PropertyType** | A single field encoding both storage type and input shape — see the table below |
| **PropertyVisibility** | `VISIBLE`, `READ_ONLY`, `HIDDEN` — enforced when writing instance data |
| **EnumTypeDefinition** / **EnumValueDefinition** | A reusable picklist (like a Salesforce global picklist / HubSpot enumeration), with ordered `itemLabel`/`itemValue` pairs |
| **SchemaAssociation** | A relationship between two schemas: cardinality (`ONE_TO_ONE`, `ONE_TO_MANY`, `MANY_TO_MANY`), a `bidirectional` flag, and directional labels (`forwardLabel`, e.g. "orders"; `inverseLabel`, e.g. "is ordered by" — required only when bidirectional) |

`PropertyType` used to be two separate fields (`baseType` x `inputType`); they're merged into
one, since in practice only specific combinations ever made sense. Each value fixes both the
instance-value shape a write must supply and which `SchemaProperty` side-fields apply:

| `PropertyType` | Instance value shape | `enumTypeInternalName` | `currencyCode` |
|---|---|---|---|
| `NUMBER` | a single number | — | — |
| `STRING` | a single string | — | — |
| `DATE` | a single `yyyy-MM-dd` string | — | — |
| `TIME` | a single `HH:mm:ss` string | — | — |
| `DATETIME` | a single ISO-8601 instant string | — | — |
| `EMAIL` | a single string, validated as an email address | — | — |
| `PHONE_NUMBER` | a single string, validated as a phone number | — | — |
| `CURRENCY` | a single non-negative number with at most 2 decimal places (normalized to exactly 2, e.g. `19.5` → `19.50`) | — | **required**, a 3-letter ISO 4217 code, e.g. `USD` |
| `SELECT_SINGLE` | a single `itemValue` of the referenced enum type | **required** | — |
| `SELECT_MULTIPLE` | a non-empty JSON array of `itemValue`s of the referenced enum type | **required** | — |
| `CALCULATED` | never written directly — computed from a formula; see [Calculated properties](#calculated-properties) | — | — |

`enumTypeInternalName`/`currencyCode` are rejected (400) if supplied for a `PropertyType` that
doesn't use them, and required (400) for the ones that do. A property can also be marked
`required: true`: a create (or an update that explicitly touches that property) must then
supply a non-null, non-empty value for it, enforced in `InstanceValidationService` — on create
specifically, every `required` property must be present, since create has no notion of
"leave the rest as they were". All of this applies identically whether the property/instance
was written through REST or GraphQL. (`CALCULATED` is exempt from both rules — it's always
`READ_ONLY` and never `required`, enforced at creation time.)

Every metadata entity carries `@Version` optimistic locking, `createdDate`/`lastUpdatedDate`
auditing, and an immutable `internalName` (the API identifier) alongside an editable
`displayName`.

### Instances (the data)

Instance data is stored **EAV-style** (Entity-Attribute-Value): exactly one `InstancePropertyValue`
row per `(instance, property)` pair, regardless of `PropertyType` — a `SELECT_MULTIPLE`
property's selections are joined into that single row as a comma-separated string (e.g.
`"A,B"`) rather than spread across multiple rows. The value itself is always a single
canonical string column; `PropertyValueCodec` is the one place that knows how to validate,
encode and decode each `PropertyType`'s canonical string form (so a `NUMBER`'s canonical form
is its plain decimal string, a `DATE`'s is `LocalDate.toString()`, and so on).

Collapsing five typed columns into one text column means a plain index on that column can no
longer accelerate numeric/date range comparisons the way a typed column could: filtering,
sorting and reporting with `GT`/`GTE`/`LT`/`LTE` compare a JPQL `CAST(property_value AS ...)`
expression, chosen per the property's `PropertyType` (see `InstanceEavQuerySupport`), which a
plain B-tree index over the raw text doesn't cover. `EQ`/`NEQ`/`CONTAINS` still compare the raw
column directly and are unaffected. `EQ` on a `SELECT_MULTIPLE` property also only matches an
exact full list (e.g. `"A,B"`), not "list contains A" — `CONTAINS` is the closer fit for "does
this multi-select include this value", with the caveat that it's a plain substring match, not
delimiter-aware. This is a deliberate simplicity-over-indexing tradeoff; a schema with
reporting-heavy NUMBER/DATE/CURRENCY properties over a large instance table would want the old
typed-column design back.

- **SchemaInstance** — one record of a given schema
- **InstancePropertyValue** — the EAV rows backing its property values
- **InstanceAssociation** — a link between two instances, created under a `SchemaAssociation`, with its cardinality enforced at write time

## Code layout

```
com.ronald.crm
├── common            cross-cutting: base entities, exceptions, batch/error web types, cache config
├── metadata
│   ├── domain        JPA entities + enums for schemas/properties/enum types/associations
│   ├── repository    Spring Data JPA repositories
│   ├── validator     business-rule validation beans (one per resource)
│   ├── assembler     DTO <-> entity mapping beans (one per resource)
│   ├── service       orchestration: fetch -> validate -> assemble -> persist (+ caching)
│   └── web           controllers + request/response DTOs
├── instance
│   ├── domain        SchemaInstance, InstancePropertyValue (EAV), InstanceAssociation
│   ├── repository
│   ├── service        validation, EAV <-> Map mapping, CRUD, filter/sort query, reporting, associations
│   └── web            controllers + request/response DTOs
├── webhook
│   ├── domain        Webhook (eventType + url, optionally schema-scoped), WebhookDelivery + their enums
│   ├── repository
│   ├── validator     WebhookValidator — schema existence + duplicate-registration checks
│   ├── assembler     WebhookAssembler — DTO <-> entity mapping
│   ├── service        WebhookService (CRUD + cached subscriber lookup), WebhookDispatchService (fan-out to subscribers), WebhookSender (POST + retries), WebhookDeliveryLog + its daily cleanup
│   ├── listener       WebhookEventListener — bridges instance domain events to delivery
│   ├── config        async executors + RestClient beans for delivery
│   └── web            controller + request/response + payload DTOs
└── graphql           GraphQL controllers (@QueryMapping/@MutationMapping) over the same
                      metadata/instance services, custom Long/DateTime/JSON scalars, and the
                      GraphQL exception mapping — see "GraphQL API" below
```

## REST API

All list endpoints are paginated (standard Spring `Pageable` query params: `page`, `size`,
`sort`). Metadata resources are addressed by their immutable `internalName`; instances are
addressed by numeric `id`. The two instance endpoints whose `page`/`size` live in the request
body instead of query params, `/query` and `/search`, cap `size` at `crm.search.max-page-size`
(default `500`, in `application.properties`) — a request asking for more is a 400, since either
could otherwise match and try to return thousands of instances in one page.

Every paginated response is a `PageDto`, not Spring Data's `Page` serialized as-is (which Spring
Boot warns against at startup: that JSON layout is an internal implementation detail, not a
stable contract):

```json
{ "content": [ ... ], "totalElements": 42, "totalPages": 3, "number": 0, "size": 20 }
```

This is the same shape GraphQL's `*Page` types use, so both transports return identical
pagination fields for the same query.

Every **batch** endpoint takes a JSON array and returns a `BatchResult`, processing each
item independently (HubSpot-style partial success — one bad item never fails the rest):

```json
{
  "successCount": 2,
  "errorCount": 1,
  "results": [
    { "index": 0, "success": true,  "data": { ... }, "error": null },
    { "index": 1, "success": false, "data": null,     "error": "Instance property validation failed" }
  ]
}
```

Errors (single-item endpoints) return:

```json
{ "timestamp": "...", "status": 404, "error": "Not Found", "message": "Schema not found: foo", "details": [] }
```

| Status | Meaning |
|---|---|
| 400 | Validation failure (bad request body, unknown/read-only property, bad enum value, type mismatch, or a malformed request argument) |
| 404 | Resource not found — a schema, property, enum type, association, instance or [webhook](#webhooks) alike |
| 409 | Duplicate `internalName` or registration, delete blocked by dependent data, or a stale `version` (optimistic lock conflict) |
| 500 | A `CALCULATED` property's formula/dependencies are internally inconsistent in a way every save-time check already passed, and only surfaces when the formula is actually evaluated (see [Calculated properties](#calculated-properties)) — the one case here that isn't the caller's fault |

All four are the same `ApiError` shape shown above, regardless of which feature produced them —
metadata, instances and webhooks all funnel through one `GlobalExceptionHandler`.

### Metadata — Schemas

Base path: `/api/metadata/schemas`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `SchemaDefinitionCreateRequest` | `displayName`, `internalName`, `summary`, `description` |
| GET | `/` | — | paginated list |
| GET | `/{internalName}` | — | includes nested `properties` |
| PUT | `/{internalName}` | `SchemaDefinitionUpdateRequest` | `displayName`, `summary`, `description`, `version` |
| DELETE | `/{internalName}` | — | 409 if any instances exist |
| POST | `/batch/create` | `SchemaDefinitionCreateRequest[]` | |
| POST | `/batch/update` | `{internalName, request}[]` | |
| POST | `/batch/delete` | `string[]` (internalNames) | |

### Metadata — Schema Properties

Base path: `/api/metadata/schemas/{schemaInternalName}/properties`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `SchemaPropertyCreateRequest` | `displayName`, `internalName`, `summary`, `description`, `propertyType`, `visibility?`, `enumTypeInternalName?` (required iff `propertyType` is `SELECT_SINGLE`/`SELECT_MULTIPLE`), `currencyCode?` (required iff `propertyType=CURRENCY`), `required?`, `resultType?`/`formulaExpression?`/`formulaDependencies?` (required iff `propertyType=CALCULATED` — see [Calculated properties](#calculated-properties)) |
| GET | `/` | — | list (not paginated) |
| GET | `/{propertyInternalName}` | — | |
| PUT | `/{propertyInternalName}` | `SchemaPropertyUpdateRequest` | `displayName`, `summary`, `description`, `visibility`, `required`, `version` — `propertyType`/enum type/`currencyCode` are immutable after creation |
| DELETE | `/{propertyInternalName}` | — | 409 if instance data exists for this property |
| POST | `/batch/create` | `SchemaPropertyCreateRequest[]` | |
| POST | `/batch/update` | `{internalName, request}[]` | |
| POST | `/batch/delete` | `string[]` | |

### Metadata — Enum Types & Values

Base paths: `/api/metadata/enum-types`, `/api/metadata/enum-types/{enumTypeInternalName}/values`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/enum-types` | `EnumTypeCreateRequest` | `displayName`, `internalName`, `summary`, `description` |
| GET | `/enum-types` | — | paginated list, includes nested `values` |
| GET | `/enum-types/{internalName}` | — | |
| PUT | `/enum-types/{internalName}` | `EnumTypeUpdateRequest` | |
| DELETE | `/enum-types/{internalName}` | — | 409 if any property references it |
| POST | `/enum-types/batch/{create,update,delete}` | — | same batch pattern |
| POST | `.../values` | `EnumValueCreateRequest` | `itemLabel`, `itemValue`, `displayOrder?` |
| GET | `.../values` | — | ordered list |
| PUT | `.../values/{itemValue}` | `EnumValueUpdateRequest` | `itemLabel`, `displayOrder?`, `version` — `itemValue` itself is immutable |
| DELETE | `.../values/{itemValue}` | — | 409 if instance data references it |
| POST | `.../values/batch/{create,update,delete}` | — | same batch pattern |

### Metadata — Associations

Base path: `/api/metadata/associations`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `SchemaAssociationCreateRequest` | `displayName`, `internalName`, `summary`, `description`, `sourceSchemaInternalName`, `targetSchemaInternalName`, `cardinality`, `bidirectional`, `forwardLabel`, `inverseLabel?` (required iff `bidirectional=true`) |
| GET | `/` | — | paginated list |
| GET | `/{internalName}` | — | |
| PUT | `/{internalName}` | `SchemaAssociationUpdateRequest` | `displayName`, `summary`, `description`, `forwardLabel`, `inverseLabel?`, `version` — source/target schema and cardinality are immutable |
| DELETE | `/{internalName}?cascade=false` | — | 409 if any instance links exist; `cascade=true` removes them first instead of blocking |
| POST | `/batch/{create,update,delete}` | — | same batch pattern (batch delete does not cascade) |

Example — Customer "orders" Order, Order "is ordered by" Customer:

```json
POST /api/metadata/associations
{
  "displayName": "Customer Orders",
  "internalName": "customerOrders",
  "sourceSchemaInternalName": "customer",
  "targetSchemaInternalName": "order",
  "cardinality": "ONE_TO_MANY",
  "bidirectional": true,
  "forwardLabel": "orders",
  "inverseLabel": "is ordered by"
}
```

### Instances

Base path: `/api/data/{schemaInternalName}/instances`

Instance property payloads are a flat `{ "<propertyInternalName>": <value>, ... }` map.
Values follow ISO formats: `DATE` → `yyyy-MM-dd`, `DATETIME` → ISO-8601 instant, `TIME` →
`HH:mm:ss`. A `SELECT_MULTIPLE` enum property takes a JSON array of `itemValue`s instead of
a single value.

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `InstanceCreateRequest` → `{ "properties": {...} }` | |
| GET | `/` | — | paginated list |
| GET | `/{id}` | — | |
| PUT | `/{id}` | `InstanceUpdateRequest` → `{ "properties": {...}, "version": n }` | only the properties present in the map are replaced; others are untouched |
| DELETE | `/{id}` | — | |
| POST | `/batch/create` | `InstanceCreateRequest[]` | |
| POST | `/batch/update` | `{id, request}[]` | |
| POST | `/batch/delete` | `number[]` (ids) | |
| POST | `/query` | `InstanceQueryRequest` | filter + sort + page over any property (see below) |
| POST | `/search` | `InstanceSearchRequest` | AND/OR/NOT criteria tree, over any property and one-hop associated properties (see below) |
| POST | `/reports` | `InstanceReportRequest` | group-by + aggregate over any property (see below) |

**`/query`** request shape:

```json
{
  "filters": [{ "property": "email", "operator": "EQ", "value": "jane@example.com" }],
  "sort":    [{ "property": "lastName", "direction": "ASC" }],
  "page": 0,
  "size": 20
}
```

`operator` is one of `EQ, NEQ, GT, GTE, LT, LTE, CONTAINS` (`CONTAINS` does a `LIKE` match).

**`/search`** is a richer alternative to `/query`: its `criteria` is a tree, so `AND`/`OR`/`NOT`
nest arbitrarily rather than being limited to one flat `AND` list, and a condition can also reach
one property on an *associated* instance instead of only the instance's own.

```json
{
  "criteria": { ... },
  "sort": [{ "property": "lastName", "direction": "ASC" }],
  "page": 0,
  "size": 20
}
```

`criteria` is one node of two shapes, discriminated by `"type"`:

| `type` | Shape | Meaning |
|---|---|---|
| `CONDITION` | `{ "type": "CONDITION", "property": "...", "operator": "...", "value": ... }` | a single comparison (a leaf) |
| `GROUP` | `{ "type": "GROUP", "operator": "AND"\|"OR"\|"NOT", "children": [ ...criteria nodes... ] }` | a boolean combination of child criteria nodes — `NOT` takes exactly one child |

`operator` is one of `EQ, NEQ, GT, GTE, LT, LTE, CONTAINS, NOT_CONTAINS, IS_KNOWN, IS_NOT_KNOWN`.
`EQ`/`NEQ` and `CONTAINS`/`NOT_CONTAINS` compare text-backed property values **case-insensitively**.
`IS_KNOWN`/`IS_NOT_KNOWN` take no `value` — they ask whether the property has ever been written at
all (an EAV property that was never set has no stored row, not a null one), not whether its current
value is non-null.

`property` is either a plain property internal name (the instance's own property, same as `/query`)
or a dotted path `"associationInternalName.propertyInternalName"` that navigates that association
**forward, one hop** (by internal name) and compares a property on the instance linked through it.
Internal names can never contain a dot, so splitting on the first one is unambiguous. There is no
dotted form for the inverse direction — searching across an association from its target schema
(the wrong side to go forward from) returns 400.

Example — customers whose `status` is "active" (any casing) OR whose linked order (via the
`orders` association) totals more than 1000:

```json
POST /api/data/customer/instances/search
{
  "criteria": {
    "type": "GROUP",
    "operator": "OR",
    "children": [
      { "type": "CONDITION", "property": "status", "operator": "EQ", "value": "active" },
      { "type": "CONDITION", "property": "orders.total", "operator": "GT", "value": 1000 }
    ]
  },
  "sort": [{ "property": "lastName", "direction": "ASC" }],
  "page": 0,
  "size": 20
}
```

Example — customers with a known email address that are NOT in the "EU" region:

```json
POST /api/data/customer/instances/search
{
  "criteria": {
    "type": "GROUP",
    "operator": "AND",
    "children": [
      { "type": "CONDITION", "property": "email", "operator": "IS_KNOWN" },
      {
        "type": "GROUP",
        "operator": "NOT",
        "children": [
          { "type": "CONDITION", "property": "region", "operator": "EQ", "value": "EU" }
        ]
      }
    ]
  }
}
```

Response is a paginated `Page<InstanceResponse>`, the same shape every other instance list
endpoint returns.

**`/reports`** request shape:

```json
{
  "groupByProperty": "status",
  "aggregate": "SUM",
  "aggregateProperty": "amount",
  "filters": []
}
```

`aggregate` is one of `COUNT, SUM, AVG, MIN, MAX` (default `COUNT`). `SUM`/`AVG`/`MIN`/`MAX`
require `aggregateProperty` to be a `NUMBER` or `CURRENCY` property; `COUNT` ignores it.
Response is a list of `{ "groupValue": ..., "aggregateValue": ... }` rows.

### Instance associations

Base path: `/api/data/{schemaInternalName}/instances/{id}/associations/{associationInternalName}`

All four endpoints take an optional `direction` query param (`FORWARD` or `INVERSE`).

| Method | Path | Body | Notes |
|---|---|---|---|
| GET | `/?direction=` | — | paged linked instances (`page`/`size` query params) in the direction implied by `{id}`'s schema |
| POST | `/?direction=` | `{ "targetInstanceId": n }` | links; cardinality (1-1 / 1-*) is enforced |
| DELETE | `/{targetInstanceId}?direction=` | — | unlinks |
| POST | `/batch/link?direction=` | `number[]` | |
| POST | `/batch/unlink?direction=` | `number[]` | |

For a `bidirectional` association, both the source and target schema's instance path can
navigate it by the same `associationInternalName`; for a one-directional association, only
the source schema's instance path can. `direction` is normally inferred from `{id}`'s schema and
can be omitted — except for a **self-referencing bidirectional** association (source and target
schema are the same), where it's required: `FORWARD` navigates source→target (e.g. "direct
reports"), `INVERSE` navigates target→source (e.g. "reports to"). Omitting it in that case is a
400, since the schema alone can't tell which side was meant.

**Cardinality enforcement** on link (409 on violation):

| `cardinality` | Enforced as |
|---|---|
| `ONE_TO_ONE` | neither the source nor the target instance may already have a link under this association |
| `ONE_TO_MANY` | the target instance may not already have a link (one source can link to many targets; a target can have at most one source) |
| `MANY_TO_MANY` | unconstrained |

Both link and unlink are **idempotent**: linking a pair that's already linked under that
association succeeds as a no-op (not a duplicate-conflict error), and unlinking a pair that
isn't linked also succeeds as a no-op (not a 404) — unlike most other delete-style endpoints in
this API, which 404 on a missing resource.

Linking or unlinking an association publishes an internal domain event (which is what lets a
`CALCULATED` property whose formula reads an association's far side recompute the moment the
link changes — see the compute-timing note in [Calculated properties](#calculated-properties)),
but **never a webhook** — unlike a direct instance create/update/delete, which always does (see
[Webhooks](#webhooks)). There is no `ASSOCIATION_LINKED`/`UNLINKED` webhook event type today.

## GraphQL API

A single endpoint, `POST /graphql` (GraphiQL at `/graphiql`), backed by Spring for GraphQL
and the schema at `src/main/resources/graphql/schema.graphqls`. Every resolver delegates to
the exact same `@Service` beans as the REST controllers (`SchemaDefinitionService`,
`InstanceQueryService`, etc.) — there is no separate GraphQL business logic, so the two APIs
can never drift in behavior, only in transport shape. Where a GraphQL input type's fields
match an existing REST request record (e.g. `SchemaDefinitionInput` ~ `SchemaDefinitionCreateRequest`),
Spring binds the GraphQL argument straight onto that same Java record — there's no parallel
set of GraphQL-only request classes to maintain.

That same record also carries Jakarta Bean Validation annotations (`@NotBlank`, `@Pattern`,
etc.), which Spring MVC's `@Valid @RequestBody` enforces automatically on the REST side —
Spring for GraphQL does not do this for `@Argument`-bound records on its own. Every GraphQL
controller whose mutation binds one of these constrained create/update records is annotated
`@Validated`, with `@Valid` on that specific argument, so the same bean-validation constraints
(not just the business-rule ones each service's own validator checks) apply on both
transports — a `ConstraintViolationException` from that maps to `BAD_REQUEST` the same way a
`ValidationException` does (see Errors, below). This mirrors REST's own create/update
endpoints one for one; REST's `/query`, `/reports` and every `batch/*` endpoint don't apply
`@Valid` to their bodies either, so GraphQL's equivalents (`searchInstances`,
`instanceReport`; there's no GraphQL `batch/*`) intentionally don't either — the goal is
parity with REST as it actually behaves, not stricter-than-REST validation.

**Custom scalars** (GraphQL has no built-in equivalents):

| Scalar | Maps to | Used for |
|---|---|---|
| `Long` | `java.lang.Long` | ids, `@Version` fields |
| `DateTime` | `java.time.Instant` (ISO-8601 string on the wire) | `createdDate`, `lastUpdatedDate` |
| `JSON` | arbitrary `Map`/`List`/scalar | instance `properties`, filter/report `value`s — anything shaped by runtime metadata rather than a fixed type |

**Queries**: `schema`, `schemas`, `property`, `enumType`, `enumTypes`, `association`,
`associations`, `instance`, `instances`, `searchInstances` (filter + sort, the GraphQL
equivalent of REST's `/query`), `searchInstancesByCriteria` (AND/OR/NOT criteria tree, the
GraphQL equivalent of REST's `/search` — see below), `instanceReport` (group-by + aggregate,
equivalent of `/reports`), `linkedInstances`, `webhook`, `webhooks` (filter by `eventType`
and/or `schemaInternalName`, paginated, same as REST's `GET /api/webhooks`).

**`searchInstancesByCriteria`** mirrors REST's [`/search`](#instances): same criteria tree,
same operators, same one-hop-forward dotted-path associated properties, same
`crm.search.max-page-size` cap on `size` (also shared with `searchInstances`, since both go
through the same `InstanceEavQuerySupport.resolvePageSize`). GraphQL has no union *input*
type, so the tree (`SearchCriteria`'s `CONDITION`/`GROUP` split in REST) is expressed as one
flat recursive input, `SearchCriteriaInput`, discriminated by `type`, with a `CONDITION`
node's fields (`property`, `comparisonOperator`, `value`) and a `GROUP` node's fields
(`logicalOperator`, `children`) both declared but only one set populated per node —
`InstanceGraphQlController` converts it to the real `SearchCriteria` tree before delegating to
the same `InstanceSearchService` REST uses, rejecting a node missing the fields its `type`
needs as a `ValidationException` (`BAD_REQUEST`):

```graphql
query {
  searchInstancesByCriteria(schemaInternalName: "customer", criteria: {
    type: GROUP
    logicalOperator: OR
    children: [
      { type: CONDITION, property: "status", comparisonOperator: EQ, value: "active" }
      { type: CONDITION, property: "orders.total", comparisonOperator: GT, value: 1000 }
    ]
  }) {
    totalElements
    content { id properties }
  }
}
```

**Mutations**: `create`/`update`/`delete` for `Schema`, `Property`, `EnumType`, `EnumValue`
and `Association`, plus `createInstance`/`updateInstance`/`deleteInstance`,
`linkInstances`/`unlinkInstances`, and `createWebhook`/`deleteWebhook`. There is no GraphQL
equivalent of REST's `batch/*` endpoints — those remain REST-only; GraphQL already lets a
client batch independent mutations into one request via aliases.

A [`CALCULATED` property](#calculated-properties)'s `resultType`/`formulaExpression`/
`formulaDependencies` are first-class fields on the same `Property` query type and
create/update input types REST uses — full parity there, same validation, same
`FormulaEvaluationService` underneath.

[Webhooks](#webhooks) have full parity with REST except for one thing: there is no
`updateWebhook` mutation, because there's no REST `PUT /api/webhooks/{id}` either — every
`Webhook` field is immutable after creation on both transports, so changing a registration
means deleting it and creating a new one. A webhook still fires on instance data created,
updated or deleted through a GraphQL mutation exactly as it would through REST, since it sits
downstream of the same instance-layer domain events, published once per write regardless of
which transport made it — that part was always true, registration/lookup/removal are what
this adds.

Example — create a Customer instance, then query it back:

```graphql
mutation {
  createInstance(schemaInternalName: "customer", properties: {
    firstName: "Jane", lastName: "Doe", email: "jane@example.com"
  }) {
    id
    version
    properties
  }
}

query {
  searchInstances(schemaInternalName: "customer",
      filters: [{ property: "email", operator: EQ, value: "jane@example.com" }]) {
    totalElements
    content { id properties }
  }
}
```

**Errors**: GraphQL responses are always `200 OK`; failures appear in the response's
`errors[]` array instead of an HTTP status. `GraphQlExceptionResolver` maps most of the same
exceptions `GlobalExceptionHandler` maps for REST, using Spring GraphQL's `errorType`
(`NOT_FOUND`, `BAD_REQUEST`) plus an `extensions.classification` of `CONFLICT` for
duplicate-name, cardinality, and stale-`version` failures (GraphQL has no 409 equivalent)
and an `extensions.details` list for multi-message validation failures, mirroring the REST
`ApiError` shape as closely as the transport allows. One REST case is *not* mirrored: a
`CALCULATED` property's internally-inconsistent formula ([the 500 case](#rest-api)) has no
`GraphQlExceptionResolver` branch, so it falls through to Spring GraphQL's default
internal-error handling — a generic masked message, not `CalculatedPropertyEvaluationException`'s
actual, actionable one the REST 500 response carries.

## Calculated properties

A `CALCULATED` property is read-only and formula-derived rather than written directly. Three
extra fields on `SchemaProperty` describe it: `resultType` (the scalar `PropertyType` the
formula's value is stored and returned under — never `SELECT_*`/`CALCULATED` itself),
`formulaExpression` (a Spring SpEL expression, compile-checked at creation time), and
`formulaDependencies` — an explicit, declared list of what the formula is allowed to read,
*not* inferred by parsing the expression:

| Dependency `type` | Reads | Declared with |
|---|---|---|
| `PROPERTY` | another property on the *same* schema | `propertyInternalName` |
| `ASSOCIATION` | a single scalar property on the far side of a `ONE_TO_ONE` association reachable from this schema (no aggregates over `ONE_TO_MANY`/`MANY_TO_MANY`) | `associationInternalName` + `farSidePropertyInternalName` |

Inside the formula, `FormulaEvaluationService` exposes exactly two functions on the SpEL root
object — `prop('internalName')` and `assocProp('associationInternalName', 'farSideProperty')`
— under a restricted `SimpleEvaluationContext` (`forReadOnlyDataBinding().withInstanceMethods()`:
no `new`, `T()`, static or bean references). Reading anything not declared as a dependency
throws rather than silently succeeding. A `CALCULATED` property can never depend on another
`CALCULATED` property, which keeps the dependency graph acyclic by construction — no
cycle-detection needed.

### Formula syntax

`formulaExpression` is a single plain [Spring SpEL](https://docs.spring.io/spring-framework/reference/core/expressions.html)
expression, not a custom DSL or a block of statements — whatever SpEL itself supports is
available, inside the restricted context above:

| Construct | Example |
|---|---|
| Numeric literal / arithmetic | `prop('amount') * 1.08` |
| String literal / concatenation (`+`) | `prop('firstName') + ' ' + prop('lastName')` |
| Comparison (`==`, `!=`, `>`, `>=`, `<`, `<=`) | `prop('amount') > 1000` |
| Logical (`and`, `or`, `!`) | `prop('amount') > 1000 and prop('region') == 'EU'` |
| Ternary (`condition ? a : b`) | `prop('amount') > 1000 ? 'High value' : 'Standard'` |
| `null` check | `prop('discount') == null ? prop('amount') : prop('amount') - prop('discount')` |

`prop(...)`/`assocProp(...)` return `null` for an absent value or an unlinked association —
there is no implicit default, so a formula that doesn't guard against `null` itself (the last
two rows above) can throw or produce a literal `"null"` string (SpEL's `+` follows Java's
string-concatenation rule for `null`) rather than failing closed. **Not available**, rejected
with `EvaluationException` at evaluation time regardless of what the restricted
`SimpleEvaluationContext` would otherwise allow: `new`, `T(...)` type references, and `@beanName`
bean references — only `prop`/`assocProp` and instance methods on the values they return (e.g.
`prop('name').toUpperCase()`) reach the expression.

The formula is only syntax-checked (parsed, not type-checked) when the property is created —
a formula that parses fine but, say, returns a `String` for a `NUMBER` `resultType` fails only
when it's actually computed (`ValidationException` from `PropertyValueCodec`, surfacing as the
instance write failing), not at property-creation time.

**Worked examples**, by `resultType`:

| `resultType` | `formulaExpression` | Dependencies | Computes |
|---|---|---|---|
| `NUMBER` | `prop('amount') - prop('discount')` | `PROPERTY` → `amount`, `PROPERTY` → `discount` | a net amount from two same-schema properties |
| `NUMBER` | `prop('discount') == null ? prop('amount') : prop('amount') - prop('discount')` | same as above | the same, tolerating a not-yet-set `discount` |
| `CURRENCY` | `prop('unitPrice') * prop('quantity')` | `PROPERTY` → `unitPrice`, `PROPERTY` → `quantity` | a line total, normalized to 2 decimal places |
| `STRING` | `prop('firstName') + ' ' + prop('lastName')` | `PROPERTY` → `firstName`, `PROPERTY` → `lastName` | a concatenated display name |
| `STRING` | `assocProp('customer_profile', 'firstName') == null ? 'Guest' : ('Hello ' + assocProp('customer_profile', 'firstName'))` | `ASSOCIATION` → `customer_profile`.`firstName` | a greeting that falls back when the association isn't linked |

**Compute timing**: every `CALCULATED` property on a schema is recomputed (and its stale
`InstancePropertyValue` row replaced, or removed if the formula now evaluates to `null` — e.g.
an unlinked association) on every `create`/`update` of its own instance, synchronously, via the
same `InstanceService` write path REST and GraphQL share. Two other changes also trigger an
asynchronous recompute after commit (`CalculatedPropertyRecomputeListener`, off its own bounded
executor), never synchronously in the request that caused them: a declared `ASSOCIATION`
dependency's far-side value changing on an *already-linked* instance, and the association link
itself being created or removed (linking recomputes the newly-reachable value immediately rather
than leaving it stale until some unrelated edit; unlinking recomputes back to the unlinked
formula result, typically no value, rather than leaving the last-linked value stuck).

A `CALCULATED` property's value, however it changes, never publishes
`InstancePropertyValueChangedEvent` — whether recomputed synchronously on its own instance's
write or asynchronously by `CalculatedPropertyRecomputeListener` on a dependent instance — and so
never fires a `PROPERTY_VALUE_CHANGED` [webhook](#webhooks); only directly-written properties do.

Deleting a property or association still read by some `CALCULATED` property's formula is blocked
(409), same as deleting anything else still referenced by dependent data — cascade included,
whether the dependency is same-schema or across a different, undeleted schema.

## Optimistic locking

Every entity carries a `@Version` (`BaseAuditableEntity`, extended by every metadata, instance
and [webhook](#webhooks) entity alike). Update requests must
include the `version` read from the last GET; a stale version returns `409`
(`ObjectOptimisticLockingFailureException`, mapped the same way for every resource type). For
instances specifically, updating property values doesn't touch any column on the
`schema_instance` row itself (only sibling EAV rows change), so the version bump there is done
with an explicit, atomically-guarded bulk UPDATE rather than relying on JPA's automatic
dirty-checking. A `Webhook` carries `@Version` too, but has no update endpoint (register a new
one, delete the old), so it never actually surfaces there.

## Caching

The metadata layer (schemas, properties, enum types/values, associations) is cached
in-process with Caffeine via Spring Cache (`@Cacheable`/`@CachePut`/`@CacheEvict`), since
it's read on nearly every instance operation but changes rarely. The cache lives on the
service layer, so REST and GraphQL requests for the same resource share one cache entry. Instance data itself is
never cached — it's high volume and its read patterns (filters, reports) are too varied for
a simple key-based cache to help. Where one resource's cached response embeds another's data
(e.g. a schema's response embeds its properties), the owning write path evicts both caches.

A cache change made inside a transaction is applied immediately, and the affected entries are evicted
again when the transaction completes (`TransactionSafeCacheManager`). Otherwise another request could
cache the old data again just before the commit, or a rolled-back change could stay in the cache.

The same pattern extends to [webhook](#webhooks) subscriber lookups
(`WebhookService.findSubscribers`, cache name `webhookSubscribers`, keyed by
`eventType:schemaInternalName`), read on every matching instance write just like metadata;
registering or deleting a webhook clears that whole cache rather than evicting one key (see
[Webhooks](#webhooks) for why).

## Webhooks

A **webhook** is a subscription: deliver a JSON payload to a URL when something happens to
instance data. It is registration-only: a subscriber just gets notified, and any conditions or
business logic are up to the subscriber.

Base path: `/api/webhooks`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `WebhookCreateRequest` | `eventType`, `url` (absolute, `^https?://`), `schemaInternalName?` |
| GET | `/?eventType=&schemaInternalName=` | — | paginated list, optionally filtered by either |
| GET | `/{id}` | — | |
| DELETE | `/{id}` | — | no update endpoint — delete and re-register to change a subscription |

`eventType` is one of `INSTANCE_CREATED`, `INSTANCE_UPDATED`, `INSTANCE_DELETED`,
`PROPERTY_VALUE_CHANGED` (`WebhookEventType`). Metadata-definition changes (Schema/Property/EnumType/
Association edits) are out of scope — only `SchemaInstance`/`InstancePropertyValue` activity
publishes an event today.

`schemaInternalName` is optional: omit it to subscribe to the event for every schema, or set it
(validated against live schema metadata — 404 if unknown) to scope delivery to just that one
schema. The same `(eventType, url)` pair can be registered once globally and again for a specific
schema — uniqueness is the 3-column combination `(eventType, url, schemaInternalName)`, not just
the first two.

### Payload shapes

`INSTANCE_CREATED` POSTs an `InstanceEventPayload`:

```json
{
  "eventType": "INSTANCE_CREATED",
  "schemaInternalName": "customer",
  "instanceId": 42,
  "occurredAt": "2026-12-27T10:15:30Z"
}
```

`INSTANCE_UPDATED` / `INSTANCE_DELETED` POST an `InstanceHistoryPayload`, which adds
`historicalProperties`: a snapshot of all the instance's property values from just before the update
or delete. It has the same form as `properties` in an instance response, with `CALCULATED` values
included and properties without a value left out:

```json
{
  "eventType": "INSTANCE_UPDATED",
  "schemaInternalName": "customer",
  "instanceId": 42,
  "historicalProperties": { "firstName": "Jane", "lastName": "Doe", "email": "jane@old.com" },
  "occurredAt": "2026-12-27T10:15:30Z"
}
```

`PROPERTY_VALUE_CHANGED` POSTs one `PropertyValueChangedPayload` **per property that actually
changed** in that write — an update touching 3 properties where only 1 value actually changed
fires exactly one of these, not three:

```json
{
  "eventType": "PROPERTY_VALUE_CHANGED",
  "schemaInternalName": "customer",
  "instanceId": 42,
  "propertyInternalName": "email",
  "oldValue": "jane@old.com",
  "newValue": "jane@example.com",
  "occurredAt": "2026-12-27T10:15:30Z"
}
```

A `CALCULATED` property's value never fires `PROPERTY_VALUE_CHANGED`, however it changes — only
directly-written properties do (see [Calculated properties](#calculated-properties)).

### Delivery model

- **Async, after commit, best-effort.** The instance layer only publishes a Spring
  `ApplicationEvent` and knows nothing about webhooks; `WebhookEventListener` bridges that
  (`@TransactionalEventListener(phase = AFTER_COMMIT)`) to `WebhookDispatchService.dispatch(...)`,
  which runs `@Async` on a small bounded thread pool. Each delivery is then sent on its own virtual
  thread, at most 20 requests at a time. The API call never waits on a subscriber, and a rolled-back
  write never fires a webhook.
- **Retries** use Spring's `@Retryable` (`WebhookSender`). Only a 2xx response counts as delivered:

  | Result | Action |
  |---|---|
  | No response (timeout, connection refused), 408, 429, 5xx | sent again after 30s, 2m and 6m, then given up |
  | Any other status, including a redirect (not followed), or an unusable URL | given up immediately |

  `crm.webhook.retry.*` sets the schedule. Waits vary a little at random so retries don't all arrive
  together.
- **Events can be missed.** Pending retries live in memory only, so deliveries in progress when the
  app stops are lost, and so are new ones while 1000 are already in progress. Don't rely on webhooks
  alone where every event matters.
- **Deleting a schema with `cascade=true`** sends an `INSTANCE_DELETED` for each instance deleted with
  it, then removes the webhooks registered for just that schema, with or without `cascade`. All-schema
  webhooks stay. Deliveries beyond the 1000 in progress are recorded as `FAILED` and not sent, so a very large
  schema can miss some.
- **Events can arrive twice or out of order**, e.g. when a subscriber handles a request but times out
  before answering. Every attempt of a delivery carries the same `X-Webhook-Delivery-Id` header: use
  it to ignore duplicates, and compare `occurredAt` for order.
- **Every delivery is recorded** in the `webhook_delivery` table: payload, number of attempts, latest
  HTTP status and error, and `status`: `SUCCEEDED`, `FAILED` (given up), or `PENDING`. One that stays
  `PENDING` for longer than the retry schedule was lost when the app stopped. The table is only a
  record; nothing is sent from it.
- **The log is cleaned up daily** (03:00 server time), since payloads can contain property values:
  `SUCCEEDED` rows are deleted after 7 days, all others after 30. `crm.webhook.log.*` sets the time
  and both periods. Deleting a webhook deletes its rows right away,
  except when it goes with its schema: its last events may still be on their way.
- **A subscriber may write back to the CRM, but there is no loop protection.** Its writes fire
  webhooks like any other, possibly the same one again. `INSTANCE_UPDATED` fires on every update,
  even one that changes nothing; `PROPERTY_VALUE_CHANGED` only fires when a value really changed, so
  prefer that and skip writes that aren't needed. Read the instance's current `version` first, and
  handle a `409`.
- Each POST uses a dedicated `RestClient` with a 5s connect / 10s read timeout, so one slow or
  unreachable subscriber can't hang a request indefinitely.
- Subscriber lookups are cached per `eventType:schemaInternalName` key, since the dispatcher looks
  one up on every matching instance write. Creating or deleting a webhook clears the whole cache
  rather than evicting a single key, since an all-schema (`schemaInternalName = null`)
  registration feeds into every per-schema cache entry for its event type — acceptable since
  webhook registration changes are rare compared to instance writes.
- Deleting a webhook is never blocked.

## Pre-built Customer schema

Seeded via Liquibase (`src/main/resources/db/changelog/003-seed-customer-schema.yaml`):

| Property | internalName | propertyType | required |
|---|---|---|---|
| First Name | `firstName` | STRING | yes |
| Last Name | `lastName` | STRING | yes |
| Birth Date | `birthDate` | DATE | no |
| Email | `email` | EMAIL | no |
| Address | `address` | STRING | no |
| Phone | `phone` | PHONE_NUMBER | no |

This is the only seed data in the app: no `CALCULATED` property or [webhook](#webhooks) ships
pre-configured for `customer` (or any schema). An application built on this backend registers its own.

```bash
curl -X POST http://localhost:8080/api/data/customer/instances \
  -H "Content-Type: application/json" \
  -d '{"properties":{"firstName":"Jane","lastName":"Doe","email":"jane@example.com"}}'
```

A full walkthrough, against this one pre-built schema, registering a webhook and then
triggering it with an instance update:

```bash
# 1. Register a webhook for any property change on a customer (see Webhooks)
curl -X POST http://localhost:8080/api/webhooks \
  -H "Content-Type: application/json" \
  -d '{"eventType":"PROPERTY_VALUE_CHANGED","url":"https://example.com/hooks/customer","schemaInternalName":"customer"}'

# 2. Update the Jane Doe instance's phone (id 1, assuming a fresh database), which POSTs to the
#    webhook URL above (async)
curl -X PUT http://localhost:8080/api/data/customer/instances/1 \
  -H "Content-Type: application/json" \
  -d '{"properties":{"phone":"+1-555-0100"},"version":0}'
```

## Further reference

* [Spring Boot Gradle Plugin Reference](https://docs.spring.io/spring-boot/4.1.2/gradle-plugin)
* [Spring Web (MVC)](https://docs.spring.io/spring-boot/4.1.2/reference/web/servlet.html)
* [Spring Data JPA](https://docs.spring.io/spring-boot/4.1.2/reference/data/sql.html#data.sql.jpa-and-spring-data)
* [Liquibase migrations in Spring Boot](https://docs.spring.io/spring-boot/4.1.2/how-to/data-initialization.html#howto.data-initialization.migration-tool.liquibase)
* [Spring Cache abstraction](https://docs.spring.io/spring-framework/reference/integration/cache.html)
* [Spring Expression Language (SpEL)](https://docs.spring.io/spring-framework/reference/core/expressions.html)
* [SpringDoc OpenAPI](https://springdoc.org/)
* [Spring for GraphQL](https://docs.spring.io/spring-graphql/reference/)
