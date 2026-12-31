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
- H2 (in-memory), Liquibase for schema migrations and seed data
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
- H2 console: `http://localhost:8080/h2-console` (JDBC URL `jdbc:h2:mem:crmdb`, user `sa`, no password)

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
│   ├── service        WebhookService (CRUD + cached subscriber lookup), WebhookDeliveryQueue (stored deliveries), WebhookDeliveryWorker (sending), WebhookRetryPolicy
│   ├── listener       WebhookEventListener — bridges instance domain events to delivery
│   ├── config        async executor, polling + RestClient beans for delivery
│   └── web            controller + request/response + payload DTOs
├── workflow
│   ├── domain        WorkflowDefinition, WorkflowCondition, WorkflowAction + their enums
│   ├── repository
│   ├── validator     WorkflowValidator — validates + canonicalizes a workflow against live schema metadata
│   ├── assembler     WorkflowAssembler — DTO <-> entity mapping
│   ├── service       WorkflowDefinitionService (CRUD), WorkflowActionParamsCodec
│   ├── listener      WorkflowEventListener (runs the chain loop), WorkflowMatcher (trigger + conditions) and WorkflowActionExecutor (runs actions)
│   ├── handler       WorkflowActionHandler SPI + sample CUSTOM handler beans (e.g. notifySlack)
│   └── web           controller + request/response DTOs
└── graphql           GraphQL controllers (@QueryMapping/@MutationMapping) over the same
                      metadata/instance services, custom Long/DateTime/JSON scalars, and the
                      GraphQL exception mapping — see "GraphQL API" below
```

## REST API

All list endpoints are paginated (standard Spring `Pageable` query params: `page`, `size`,
`sort`). Metadata resources are addressed by their immutable `internalName`; instances are
addressed by numeric `id`.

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
| 404 | Resource not found — a schema, property, enum type, association, instance, [webhook](#webhooks) or [workflow](#workflow-engine) alike |
| 409 | Duplicate `internalName` or registration, delete blocked by dependent data, or a stale `version` (optimistic lock conflict) |
| 500 | A `CALCULATED` property's formula/dependencies are internally inconsistent in a way every save-time check already passed, and only surfaces when the formula is actually evaluated (see [Calculated properties](#calculated-properties)) — the one case here that isn't the caller's fault |

All four are the same `ApiError` shape shown above, regardless of which feature produced them —
metadata, instances, webhooks and workflows all funnel through one `GlobalExceptionHandler`.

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

Linking or unlinking an association **never publishes any domain event** — unlike a direct
instance create/update/delete, which always does (see [Webhooks](#webhooks) and
[Workflow engine](#workflow-engine)). There is no `ASSOCIATION_LINKED`/`UNLINKED` webhook or
workflow trigger type today, and it's also why a `CALCULATED` property whose formula reads an
association's far side doesn't recompute the moment the link changes — see the compute-timing
note in [Calculated properties](#calculated-properties).

## GraphQL API

A single endpoint, `POST /graphql` (GraphiQL at `/graphiql`), backed by Spring for GraphQL
and the schema at `src/main/resources/graphql/schema.graphqls`. Every resolver delegates to
the exact same `@Service` beans as the REST controllers (`SchemaDefinitionService`,
`InstanceQueryService`, etc.) — there is no separate GraphQL business logic, so the two APIs
can never drift in behavior, only in transport shape. Where a GraphQL input type's fields
match an existing REST request record (e.g. `SchemaDefinitionInput` ~ `SchemaDefinitionCreateRequest`),
Spring binds the GraphQL argument straight onto that same Java record — there's no parallel
set of GraphQL-only request classes to maintain.

**Custom scalars** (GraphQL has no built-in equivalents):

| Scalar | Maps to | Used for |
|---|---|---|
| `Long` | `java.lang.Long` | ids, `@Version` fields |
| `DateTime` | `java.time.Instant` (ISO-8601 string on the wire) | `createdDate`, `lastUpdatedDate` |
| `JSON` | arbitrary `Map`/`List`/scalar | instance `properties`, filter/report `value`s — anything shaped by runtime metadata rather than a fixed type |

**Queries**: `schema`, `schemas`, `property`, `enumType`, `enumTypes`, `association`,
`associations`, `instance`, `instances`, `searchInstances` (filter + sort, the GraphQL
equivalent of REST's `/query`), `instanceReport` (group-by + aggregate, equivalent of
`/reports`), `linkedInstances`.

**Mutations**: `create`/`update`/`delete` for `Schema`, `Property`, `EnumType`, `EnumValue`
and `Association`, plus `createInstance`/`updateInstance`/`deleteInstance` and
`linkInstances`/`unlinkInstances`. There is no GraphQL equivalent of REST's `batch/*`
endpoints — those remain REST-only; GraphQL already lets a client batch independent
mutations into one request via aliases.

A [`CALCULATED` property](#calculated-properties)'s `resultType`/`formulaExpression`/
`formulaDependencies` are first-class fields on the same `Property` query type and
create/update input types REST uses — full parity there, same validation, same
`FormulaEvaluationService` underneath.

[Webhooks](#webhooks) and the [workflow engine](#workflow-engine) are **REST-only**: neither
appears anywhere in `schema.graphqls`, so `/api/webhooks` and `/api/workflows` have no GraphQL
equivalent — a webhook or workflow is always registered through REST. Once registered, though,
each still fires on instance data created, updated or deleted through a GraphQL mutation exactly
as it would through REST, since both sit downstream of the same instance-layer domain events,
published once per write regardless of which transport made it.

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
same `InstanceService` write path REST and GraphQL share. When a declared `ASSOCIATION`
dependency's far-side value changes on an *already-linked* instance, `CALCULATED` properties
that depend on it are recomputed on whatever instance is linked to it, asynchronously after
commit (`CalculatedPropertyRecomputeListener`, off its own bounded executor) — never
synchronously in the request that changed the far side. **Known limitation**: linking or
unlinking an association does not itself trigger a recompute (no event fires for that today);
a newly-linked instance's `CALCULATED` value only catches up on its own next create/update, or
the next time something it depends on changes.

A `CALCULATED` property's value, however it changes, never publishes
`InstancePropertyValueChangedEvent` — whether recomputed synchronously on its own instance's
write or asynchronously by `CalculatedPropertyRecomputeListener` on a dependent instance — and so
never fires a `PROPERTY_VALUE_CHANGED` [webhook](#webhooks) or [workflow](#workflow-engine); only
directly-written properties do. For the same reason, `WorkflowValidator` rejects a `CALCULATED`
property as a workflow's `triggerPropertyInternalName` (that trigger would simply never fire) and
as an `UPDATE_PROPERTY` action's target (nothing to write to directly) — see
[Workflow engine](#workflow-engine). A workflow *condition* can still read a `CALCULATED`
property's current value like any other property, since a condition only reads, never writes.

Deleting a property or association still read by some `CALCULATED` property's formula is blocked
(409), same as deleting anything else still referenced by dependent data — cascade included,
whether the dependency is same-schema or across a different, undeleted schema.

## Optimistic locking

Every entity carries a `@Version` (`BaseAuditableEntity`, extended by every metadata, instance
and [workflow](#workflow-engine)/[webhook](#webhooks) entity alike). Update requests must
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

The same pattern extends to [webhook](#webhooks) subscriber lookups
(`WebhookService.findSubscribers`, cache name `webhookSubscribers`, keyed by
`eventType:schemaInternalName`), read on every matching instance write just like metadata;
registering or deleting a webhook clears that whole cache rather than evicting one key (see
[Webhooks](#webhooks) for why).
**Workflow definitions are not cached at all** — `WorkflowEventListener` queries
`WorkflowDefinitionRepository` directly on every matching instance write, unlike the metadata and
webhook-subscriber lookups it otherwise parallels. No caching has been added for it so far.

## Webhooks

A **webhook** is a subscription: deliver a JSON payload to a URL when something happens to
instance data. It predates the workflow engine (below) and is registration-only — a subscriber
just gets notified; it has no conditions or in-app actions of its own.

Base path: `/api/webhooks`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `WebhookCreateRequest` | `eventType`, `url` (absolute, `^https?://`), `schemaInternalName?` |
| GET | `/?eventType=&schemaInternalName=` | — | paginated list, optionally filtered by either |
| GET | `/{id}` | — | |
| DELETE | `/{id}` | — | no update endpoint — delete and re-register to change a subscription |

`eventType` is one of `INSTANCE_CREATED`, `INSTANCE_UPDATED`, `INSTANCE_DELETED`,
`PROPERTY_VALUE_CHANGED` (`WebhookEventType`) — the same four kinds of instance-layer activity
`WorkflowTriggerType` triggers on. Metadata-definition changes (Schema/Property/EnumType/
Association edits) are out of scope — only `SchemaInstance`/`InstancePropertyValue` activity
publishes an event today.

`schemaInternalName` is optional: omit it to subscribe to the event for every schema, or set it
(validated against live schema metadata — 404 if unknown) to scope delivery to just that one
schema. The same `(eventType, url)` pair can be registered once globally and again for a specific
schema — uniqueness is the 3-column combination `(eventType, url, schemaInternalName)`, not just
the first two.

### Payload shapes

`INSTANCE_CREATED` / `INSTANCE_UPDATED` / `INSTANCE_DELETED` POST an `InstanceEventPayload`:

```json
{
  "eventType": "INSTANCE_UPDATED",
  "schemaInternalName": "customer",
  "instanceId": 42,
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

- **Stored with the write, sent after commit.** The instance layer only publishes a Spring
  `ApplicationEvent` and knows nothing about webhooks. `WebhookEventListener` stores one
  `webhook_delivery` row per subscriber in the write's own transaction (`BEFORE_COMMIT`), so a write
  and its deliveries are saved together or not at all: a rolled-back write never fires a webhook, and
  a write fails if its deliveries can't be stored.
- **Async.** `WebhookDeliveryWorker` sends them right after commit on a dedicated bounded thread pool
  (2 core / 10 max threads, a 500-deep queue). The API call never waits on a subscriber, and no
  database connection is held while sending. A poll every `crm.webhook.poll-interval` (default 5s)
  sends due retries and anything that was missed, e.g. because the app restarted or the queue was full.
- **At least once.** An attempt claims its delivery for 60 seconds. If the app stops mid-send, the
  delivery is sent again after that, so a subscriber can receive the same event twice. Every request
  carries an `X-Webhook-Delivery-Id` header that stays the same when a delivery is sent again: use it
  to ignore duplicates. Order is not guaranteed; compare `occurredAt`.
- Each POST uses a dedicated `RestClient` with a 5s connect / 10s read timeout, so one slow or
  unreachable subscriber can't hang a sending thread indefinitely.
- **Retries.** Only a 2xx response counts as delivered. What happens otherwise depends on the failure:

  | Result | Action |
  |---|---|
  | No response (timeout, connection refused), 408, 429, 5xx | sent again after the next delay in `crm.webhook.retry-delays` |
  | Any other status, including a redirect (not followed), or an unusable URL | `FAILED` immediately |

  The default delays are `30s,2m,10m,1h,6h`: 6 attempts over about 7 hours, then `FAILED`. Up to 20%
  is added at random so retries don't all arrive together. A `Retry-After` header on a 429 or 503
  postpones the retry further, up to the longest configured delay. Every failed attempt is logged at
  `WARN`, and the latest status and error are stored with the delivery.
- Stored payloads can contain property values and are not cleaned up yet, other than by deleting
  their webhook.
- Subscriber lookups are cached per `eventType:schemaInternalName` key, since the dispatcher looks
  one up on every matching instance write. Creating or deleting a webhook clears the whole cache
  rather than evicting a single key, since an all-schema (`schemaInternalName = null`)
  registration feeds into every per-schema cache entry for its event type — acceptable since
  webhook registration changes are rare compared to instance writes.
- Deleting a webhook is never blocked, and removes its stored deliveries with it.

## Workflow engine

A **workflow** automates instance-level side effects the way Salesforce Process Builder or
HubSpot Workflows do: *when* something happens to an instance of a schema, *if* its current
property values match some conditions, *then* run a sequence of actions against that instance —
no code, just REST/GraphQL-configured metadata, in the same style as schemas and properties.

Base path: `/api/workflows`

| Method | Path | Body | Notes |
|---|---|---|---|
| POST | `/` | `WorkflowDefinitionCreateRequest` | `schemaInternalName`, `name`, `triggerEventType`, `triggerPropertyInternalName?`, `active?` (default `true`), `conditions[]`, `actions[]` |
| GET | `/?schemaInternalName=` | — | paginated list, optionally filtered by schema |
| GET | `/{id}` | — | |
| PUT | `/{id}` | `WorkflowDefinitionUpdateRequest` | `name`, `active`, `conditions[]`, `actions[]`, `version` — fully replaces conditions/actions; `schemaInternalName`/`triggerEventType`/`triggerPropertyInternalName` are immutable |
| DELETE | `/{id}` | — | |

### Trigger (the "when")

`triggerEventType` is one of:

| `triggerEventType` | Fires when |
|---|---|
| `INSTANCE_CREATED` | an instance of `schemaInternalName` is created |
| `INSTANCE_UPDATED` | an instance of `schemaInternalName` is updated |
| `INSTANCE_DELETED` | an instance of `schemaInternalName` is deleted |
| `PROPERTY_VALUE_CHANGED` | `triggerPropertyInternalName` changes on an instance of `schemaInternalName` |

`triggerPropertyInternalName` is required iff `triggerEventType=PROPERTY_VALUE_CHANGED` (and
must be absent otherwise), and can't name a `CALCULATED` property — a recompute never fires
`PROPERTY_VALUE_CHANGED`. For `INSTANCE_DELETED`, the instance is already gone by the time the
workflow runs, so conditions and `CUSTOM` actions see the instance's *last known* property
values (captured immediately before deletion), not a live read, and `UPDATE_PROPERTY` actions
are rejected outright (see Actions below).

### Conditions (the "if")

`conditions[]` is a list of AND-combined guards, each `{ "propertyInternalName", "operator",
"comparisonValue?" }`, evaluated against the triggering instance's *current* value of that
property (its encoded form is resolved once per event, so condition order never affects which
workflows match). `operator` is one of:

| `operator` | Meaning | `comparisonValue` |
|---|---|---|
| `EQUALS` / `NOT_EQUALS` | value equals/doesn't equal `comparisonValue` | required; rejected on a `SELECT_MULTIPLE` property (use `CONTAINS`/`NOT_CONTAINS`) |
| `CONTAINS` / `NOT_CONTAINS` | a `SELECT_MULTIPLE` property's selections do/don't include `comparisonValue` | required; only valid on `SELECT_MULTIPLE` |
| `IS_NULL` / `IS_NOT_NULL` | value is/isn't null | must be absent |

An empty `conditions[]` list means the workflow always runs when its trigger matches.

### Actions (the "then")

`actions[]` is an ordered sequence (`sequenceIndex`, unique, low to high) run against the
triggering instance. `actionType` is one of:

| `actionType` | What it does | Fields |
|---|---|---|
| `UPDATE_PROPERTY` | writes a literal `value` to `targetPropertyInternalName` on the triggering instance, through the real instance-update path (so it still dispatches webhooks and recomputes `CALCULATED` properties, like a direct API write) | `targetPropertyInternalName`, `value` — rejected if the target is `CALCULATED`, `READ_ONLY`/`HIDDEN`, or the workflow's `triggerEventType` is `INSTANCE_DELETED` (nothing left to write to) |
| `CUSTOM` | invokes a registered `WorkflowActionHandler` Spring bean by name | `handlerKey`, `actionParams?` (freeform `Map<String, String>`) — `handlerKey` must match an actual registered bean (`WorkflowValidator` rejects an unknown one at save time); never arbitrary script execution, only application code the dev team already wrote and deployed |

For a `SELECT_MULTIPLE` target property, `UPDATE_PROPERTY`'s `value` is a comma-joined list of
`itemValue`s, same convention instance writes use. An action that throws aborts the rest of
*that workflow's* remaining actions, but never stops another workflow matched by the same
event — each matched workflow runs in its own transaction.

A sample `CUSTOM` handler, `notifySlack` (`NotifySlackWorkflowActionHandler`), ships as a stand-in
for a real Slack integration: it logs the channel/message/property values it would have sent.

### Implementing a `CUSTOM` action

A `CUSTOM` action is deliberately **not** scriptable at save time — there's no expression
language or sandboxed interpreter a workflow author can type into `actionParams`. Instead, a
developer implements `WorkflowActionHandler` as a Spring bean, and workflows reference it by that
bean's name as `handlerKey`. This keeps execution to code the dev team already wrote, compiled,
reviewed and deployed, never something supplied at workflow-configuration time.

1. **Implement the interface** (`com.ronald.crm.workflow.handler.WorkflowActionHandler`),
   registered as a named `@Component` — the bean name *is* the `handlerKey`:

   ```java
   @Component("createFollowUpTask")
   public class CreateFollowUpTaskWorkflowActionHandler implements WorkflowActionHandler {

       private final InstanceService instanceService;

       public CreateFollowUpTaskWorkflowActionHandler(InstanceService instanceService) {
           this.instanceService = instanceService;
       }

       @Override
       public void execute(WorkflowActionContext context) {
           String assignee = context.actionParams().getOrDefault("assignee", "unassigned");
           Map<String, Object> taskProperties = Map.of(
                   "subject", "Follow up on " + context.schemaInternalName() + " #" + context.instanceId(),
                   "assignee", assignee);
           instanceService.create("task", new InstanceCreateRequest(taskProperties));
       }
   }
   ```

2. **Read what the trigger gives you** from `WorkflowActionContext`:

   | Field | Contents |
   |---|---|
   | `schemaInternalName()` / `instanceId()` | which instance triggered the workflow |
   | `propertyValues()` | the triggering instance's current property values, decoded to their raw Java shape (`BigDecimal`, `LocalDate`, etc. — not `PropertyValueCodec`'s canonical strings), same as an `InstanceResponse`; for an `INSTANCE_DELETED`-triggered workflow this is the instance's *last known* values (it's already gone by the time a `CUSTOM` action runs), not a live read |
   | `actionParams()` | the `Map<String, String>` configured on this specific `WorkflowAction` (never `null`; empty map when none were set) — the handler's own free-form config, e.g. a Slack channel, a task assignee, a template key |

3. **Let failures throw.** An exception aborts the rest of *that workflow's* remaining actions
   (a later action may depend on this one), but `WorkflowEventListener` catches it per workflow,
   so it never stops a sibling workflow matched by the same event, nor the original write. Do not
   swallow exceptions inside the handler just to be "safe" — a silently-failed side effect is
   worse than a logged one.
4. **Keep it synchronous and fast.** Handlers run inline, in the same request-independent
   transaction as the rest of that workflow's actions. A handler that needs to do slow work
   (an outbound HTTP call, a large batch job) should dispatch it asynchronously itself rather than
   block here.
5. **Instance writes are loop-protected automatically.** Anything the handler writes through
   `InstanceService` carries the current workflow chain, so the chain-depth and cycle guards below
   apply to it. The chain does not follow work onto another thread: capture
   `WorkflowChainContext.current()` before handing off, and run that work inside
   `WorkflowChainContext.runWith(chain, ...)`.
6. **Reference it from a workflow**, exactly like the `notifySlack` example above, by the bean
   name chosen in step 1:

   ```json
   { "sequenceIndex": 0, "actionType": "CUSTOM", "handlerKey": "createFollowUpTask",
     "actionParams": { "assignee": "jane.doe" } }
   ```

   `WorkflowValidator` resolves `handlerKey` against the live set of registered
   `WorkflowActionHandler` beans at save time (an injected `Map<String, WorkflowActionHandler>`,
   keyed by bean name) and rejects an unknown one with a 400 — so a typo'd `handlerKey`, or one
   for a handler that was since renamed/removed, is caught at workflow-save time, not at the next
   time the trigger fires.

No other wiring is needed: no registry to update by hand, no enum to extend — Spring's
`Map<String, WorkflowActionHandler>` autowiring picks up every bean of that type automatically,
the same pattern `instanceHandlers`/webhook dispatch beans in this codebase already use.

### Execution model

- Runs **after commit** of the triggering write, in its own transaction — a rolled-back write
  never fires a workflow, and a workflow's effects (e.g. a chained `UPDATE_PROPERTY`) are
  visible by the time the original API call returns (synchronous, not `@Async`).
- The create/update response (REST, batch and GraphQL) is re-read after those workflows ran, so
  its `version` and `properties` include their changes and can be used for the next update.
- **Workflow chains**: an `UPDATE_PROPERTY`/instance-CRUD action can itself trigger another
  workflow (e.g. workflow A updates a property that workflow B's `PROPERTY_VALUE_CHANGED`
  trigger watches). `crm.workflow.max-chain-depth` (default `5`) hard-stops a chain once it
  reaches that many hops; **cycle detection** independently rejects re-running a workflow whose
  id is already in the chain that led to it (`A → B → A`), even under the depth cap — only that
  one workflow is skipped, not the whole event. The check is by workflow, not by instance: a
  `CUSTOM` handler that creates another instance of its own trigger schema doesn't re-run its own
  workflow for that new instance, while other matching workflows still run for it.
- **Database connections**: a chain's workflows run one after another, never nested, so one write
  holds at most two connections (its own plus the current workflow's) at any chain depth. Every
  concurrent write that triggers workflows still needs that second connection while holding its
  first, so keep `spring.datasource.hikari.maximum-pool-size` (set to 30) above the number of such
  writes expected at once.
- An inactive workflow (`active: false`) is never matched, but stays editable/re-activatable.
- Deleting a schema property still referenced by any workflow (its trigger, a condition, or an
  `UPDATE_PROPERTY` target) is blocked (409), same as other dependent-data guards.

### Example — flag orders placed with no address on file

```json
POST /api/workflows
{
  "schemaInternalName": "customer",
  "name": "Flag customers with no address",
  "triggerEventType": "PROPERTY_VALUE_CHANGED",
  "triggerPropertyInternalName": "phone",
  "conditions": [
    { "propertyInternalName": "address", "operator": "IS_NULL" }
  ],
  "actions": [
    { "sequenceIndex": 0, "actionType": "CUSTOM", "handlerKey": "notifySlack",
      "actionParams": { "channel": "#sales", "message": "Customer updated their phone but has no address on file" } }
  ]
}
```

`WorkflowConditionOperator` has no numeric comparison operator today — only
`EQUALS`/`NOT_EQUALS`/`CONTAINS`/`NOT_CONTAINS`/`IS_NULL`/`IS_NOT_NULL` — so a threshold-style
check (e.g. "amount > 1000") isn't expressible directly; `EQUALS` against a known value (e.g. a
`SELECT_SINGLE` status) is the closest fit for an exact-match condition.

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

This is the only seed data in the app: no `CALCULATED` property, [webhook](#webhooks) or
[workflow](#workflow-engine) ships pre-configured for `customer` (or any schema) — those are all
demonstrated below against this one schema, but registered by hand, the same way an application
built on this backend would register its own.

```bash
curl -X POST http://localhost:8080/api/data/customer/instances \
  -H "Content-Type: application/json" \
  -d '{"properties":{"firstName":"Jane","lastName":"Doe","email":"jane@example.com"}}'
```

A full walkthrough, against this one pre-built schema, registering a webhook and a workflow and
then triggering both with a single instance update:

```bash
# 1. Register a webhook for any property change on a customer (see Webhooks)
curl -X POST http://localhost:8080/api/webhooks \
  -H "Content-Type: application/json" \
  -d '{"eventType":"PROPERTY_VALUE_CHANGED","url":"https://example.com/hooks/customer","schemaInternalName":"customer"}'

# 2. Register the workflow from the Workflow engine example above: flag a customer whose
#    phone just changed but who still has no address on file
curl -X POST http://localhost:8080/api/workflows \
  -H "Content-Type: application/json" \
  -d '{
        "schemaInternalName": "customer",
        "name": "Flag customers with no address",
        "triggerEventType": "PROPERTY_VALUE_CHANGED",
        "triggerPropertyInternalName": "phone",
        "conditions": [{ "propertyInternalName": "address", "operator": "IS_NULL" }],
        "actions": [{ "sequenceIndex": 0, "actionType": "CUSTOM", "handlerKey": "notifySlack",
          "actionParams": { "channel": "#sales", "message": "Customer updated their phone but has no address on file" } }]
      }'

# 3. Update the Jane Doe instance's phone (id 1, assuming a fresh database) — no address was
#    ever set, so this single write both POSTs to the webhook URL above (async) and
#    runs the workflow's notifySlack action (synchronous; check the application log for it)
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
