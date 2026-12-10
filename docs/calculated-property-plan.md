# CALCULATED Property Type — Implementation Plan

Status snapshot: **Phase 1 merged** (PR #11, 2026-12-08). **Phase 2 implemented**, branch
`feature/calculated-property-evaluation`, PR not yet opened (2026-12-09).

## Feature summary

A new `PropertyType.CALCULATED`: a read-only property whose value is derived by a formula
(Spring SpEL) over the instance's own property values and, optionally, a single scalar
property on the far side of a 1:1 association. The computed value is materialized into the
existing `InstancePropertyValue` EAV row under the property's declared `resultType`, so
existing filter/sort/report/CAST machinery keeps working unchanged.

## Locked-in design decisions

- **Scalar lookup only** across a 1:1 association — no aggregate functions (no `sum`/`count`/
  `avg` over 1:N/N:N associations). This was an explicit scope cut from the original proposal.
- Dependencies are **declared explicitly**, not inferred by parsing the SpEL expression, as
  `SchemaPropertyFormulaDependency` rows of kind `PROPERTY` (same schema) or `ASSOCIATION`
  (1:1 only, with a designated far-side property).
- A CALCULATED property can **never depend on another CALCULATED property**, whether same-schema
  or across the association. Enforced at validation time on every dependency resolution path.
  This keeps the dependency graph acyclic by construction — no cycle-detection algorithm needed.
- CALCULATED properties **never fire the `PROPERTY_VALUE_CHANGED` webhook event.**
  `WebhookEventListener` is the sole consumer of `InstancePropertyValueChangedEvent`, so the plan
  is to simply never publish that event for a CALCULATED property's value — in both the
  create/update path (Phase 3) and the cross-instance recompute path (Phase 4). No filtering
  logic needed in the webhook dispatch code itself.
- **Expression engine**: Spring SpEL with `SimpleEvaluationContext` (restricted mode — no `new`,
  no `T()`, no bean references). SpEL has no loops, which bounds formula execution cost.
- **Storage**: materialize into `InstancePropertyValue` under `resultType` (one of the existing
  simple types — `NUMBER`, `STRING`, `DATE`, `TIME`, `DATETIME`, `EMAIL`, `PHONE_NUMBER`,
  `CURRENCY`; never `SELECT_*` or `CALCULATED` itself). Pure compute-on-read was rejected because
  it breaks CAST-based filtering/sorting/reporting.
- `PropertyVisibility.READ_ONLY` is reused to block direct instance writes to CALCULATED
  properties — no new write-guard mechanism needed.
- Delete-policy convention (block-by-default): deleting a property or a 1:1 association still
  referenced by a formula dependency is blocked with 409 Conflict. For associations, this is
  **not** bypassed by `cascade=true` — cascade only removes instance-level links, not metadata,
  so a dangling formula dependency would otherwise remain.

## Branching strategy

All 5 phases merge into a long-lived integration branch, not `main`, directly:

- Integration branch: **`feature/calculated-property`** (branched off `main`, 2026-12-08).
- Each phase gets its own branch, created off `feature/calculated-property`, with its PR
  targeting `feature/calculated-property` (not `main`).
- Only after all 5 phase PRs have merged into `feature/calculated-property` does a final PR
  merge `feature/calculated-property` into `main`.
- Standard per-phase workflow still applies otherwise: new branch → implement → full test suite
  green → commit → push → open PR → **wait for merge before starting the next phase.**

## Phase status

### Phase 1 — Metadata (DONE, merged via PR #11)

Branch: `feature/calculated-property-metadata` → merged into `feature/calculated-property`.

Delivered:
- `PropertyType.CALCULATED` enum value.
- `SchemaProperty.resultType` / `.formulaExpression` columns + `formulaDependencies` association.
- `SchemaPropertyFormulaDependency` entity (`FormulaDependencyType.PROPERTY | ASSOCIATION`,
  referencing the dependency's property/association and, for ASSOCIATION, the far-side property).
- `SchemaPropertyValidator`: forces READ_ONLY + non-required for CALCULATED; validates
  `resultType` against an allow-list of simple types; SpEL syntax compile-check on
  `formulaExpression` (`SpelExpressionParser.parseExpression`, catching `ParseException`);
  resolves and validates each declared dependency (rejects CALCULATED-depends-on-CALCULATED,
  rejects non-1:1 associations); delete-guards for referenced property/association/far-side
  property.
- REST + GraphQL DTOs/schema updated (`SchemaPropertyCreateRequest/Response`,
  `SchemaPropertyFormulaDependencyRequest/Response`, `schema.graphqls`).
- Liquibase migration `007-calculated-property.yaml` (new columns + new table + FKs + named
  indexes).
- `PropertyValueCodec` updated with an explicit `CALCULATED -> throw IllegalStateException`
  branch in all four switches, to stay exhaustive and document that CALCULATED values must only
  ever be handled under their `resultType`.
- 9 new MockMvc integration tests in `SchemaPropertyCalculatedControllerTest` (all green), full
  suite green (118 tests) at merge time.

No evaluation engine or instance-write wiring yet — this phase is metadata and validation only.

### Phase 2 — Evaluation engine (DONE, not yet merged)

Branch: `feature/calculated-property-evaluation` (off `feature/calculated-property`).

Delivered: `FormulaEvaluationService` (`instance.service` package) with a `FormulaRoot` SpEL root
object exposing exactly two functions to the expression:
- `prop(name)` — reads another property's value on the same instance.
- `assocProp(associationInternalName, farSidePropertyName)` — scalar lookup across a declared 1:1
  association to the far-side instance's property value.

Implementation notes (decisions actually taken):
- `SimpleEvaluationContext.forReadOnlyDataBinding().withInstanceMethods().build()` — verified via
  Spring docs that `forReadOnlyDataBinding()` alone does **not** enable method invocation (only
  property data-binding); `withInstanceMethods()` is required to let the expression call
  `prop(..)`/`assocProp(..)` on the root object, and it registers a `DataBindingMethodResolver`
  that explicitly does not support static methods. Confirmed by test that `T(...)`, `new ...(...)`,
  and `@beanName` all throw `EvaluationException` (no `TypeLocator`/constructor resolver/
  `BeanResolver` configured).
- `prop`/`assocProp` both check the calling property's `getFormulaDependencies()` and throw
  `IllegalStateException` for any name not actually declared there — enforced independent of
  whatever the caller's lookup function could itself resolve.
- **No persistence concerns in this service at all**: `propertyValues`/`associationValues` are
  caller-supplied `Function`/`BiFunction` lookups, not repository calls. This keeps Phase 2 a pure,
  dependency-free evaluator (no Spring context or mocks needed in its unit tests, consistent with
  this codebase's plain-unit-test convention — see `InstanceValidationServiceTest`) and defers all
  "how do we actually fetch a value" decisions to the Phase 3/4 wiring.
- 9 unit tests in `FormulaEvaluationServiceTest` (all green): same-instance property dependency,
  association scalar lookup, null-safe handling for an absent property value and an absent/unlinked
  association counterpart, rejection of an undeclared property/association dependency, and
  rejection of `T()`/`new`/`@bean` escape attempts. Full suite green (127 tests) after this change.

### Phase 3 — Synchronous same-instance compute (NOT STARTED)

Goal: wire the Phase 2 evaluator into `InstanceService.create`/`update` so that CALCULATED
properties are computed and materialized into `InstancePropertyValue` whenever an instance with
such properties is created or its dependency properties are updated.

Implementation notes to carry forward:
- Compute order: CALCULATED properties must be evaluated **after** all directly-supplied
  property values are set on the instance (since `prop(name)` may reference them), but can be
  computed in any order relative to each other (no CALCULATED-on-CALCULATED chaining by design,
  so there's no ordering dependency between them).
- **Must never publish `InstancePropertyValueChangedEvent`** for a CALCULATED property's value —
  this is the one piece of behavior the user explicitly called out up front. Verify this with a
  test that asserts `WebhookEventListener`/webhook dispatch is NOT triggered for a CALCULATED
  property change, alongside a positive test that it still fires normally for ordinary
  properties.
- Association-based (`assocProp`) dependencies are evaluated using the associated instance's
  *current* state at create/update time — Phase 4 handles keeping that fresh when the far side
  later changes.
- `FormulaEvaluationService.evaluate` takes caller-supplied lookups, not repositories — Phase 3
  must build the `propertyValues` function from the instance's just-validated in-memory values
  (decoded via `PropertyValueCodec`) and the `associationValues` function from
  `InstanceAssociationRepository` (resolve source-vs-target direction the same way
  `SchemaPropertyValidator.resolveDependency` does: compare the dependency's
  `referencedAssociation.sourceSchema`/`targetSchema` against the instance's own schema) plus
  `InstancePropertyValueRepository` on the resolved counterpart instance. Needs new non-paged
  finder methods on both repositories (single `Optional<InstanceAssociation>` /
  `Optional<InstancePropertyValue>` lookups — the existing `InstanceAssociationRepository` finders
  are `Page`-returning, sized for the list-linked-instances endpoint, not a scalar 1:1 lookup).

### Phase 4 — Async cross-instance recompute (NOT STARTED)

Goal: when an instance's property value changes, and that property is the declared far-side
target of some other schema's CALCULATED-via-ASSOCIATION dependency, recompute the dependent
instance(s)' calculated value asynchronously after commit.

Implementation notes to carry forward:
- Follow the existing webhook dispatch precedent in this codebase: `AFTER_COMMIT`
  `TransactionalEventListener`, and per [[project_crm_webhooks]] memory, AFTER_COMMIT listeners
  need non-`@Transactional` tests (the existing webhook test suite has a working pattern to
  copy).
- Lookup path: given a changed property, find `SchemaPropertyFormulaDependency` rows where
  `farSideProperty` = that property (via `existsByFarSideProperty`/an analogous `findBy`), walk
  back to the owning CALCULATED property, then find instances of that property's schema that are
  1:1-associated to the instance that just changed.
- This recompute must also **not** fire `InstancePropertyValueChangedEvent`/webhooks, consistent
  with Phase 3.
- Watch for recompute storms: a far-side change should only trigger recompute of properties that
  actually declare a dependency on it — the explicit-dependency model (vs. expression parsing)
  makes this a straightforward indexed lookup, not a broad rescan.

### Phase 5 — Delete-policy guard (DONE, landed ahead of schedule in Phase 1)

The block-by-default delete guards (blocking deletion of a property/association still referenced
by a formula dependency) only needed the Phase 1 metadata to implement, and were included in PR
#11. When this phase is formally reached, it likely just needs a final check that no further work
is required (e.g. re-verify delete-guard tests still pass once Phases 2-4 land, in case runtime
compute introduces any new state that also needs guarding).

## Final step (after all 5 phases merged)

Open a PR merging `feature/calculated-property` → `main`.

## Related memory

- `project_crm_calculated_property.md` — condensed version of this plan + live phase/PR status.
- `feedback_workflow_phased_prs.md` — general phased-PR workflow + the long-lived
  integration-branch variant.
- `project_crm_webhooks.md` — webhook event model this feature must avoid triggering.
- `project_crm_architecture.md` — base Schema/Property/Instance/Association model.
