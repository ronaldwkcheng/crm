# Workflow Engine — Implementation Plan

Adds Salesforce/HubSpot-style workflow automation: a trigger (instance event + conditions) that runs
an ordered list of actions against the triggering instance. Built on the existing instance domain
event bus (`InstanceCreatedEvent`, `InstanceUpdatedEvent`, `InstancePropertyValueChangedEvent`,
`InstanceDeletedEvent`) that `webhook` and the CALCULATED-property recompute listener already consume.

Three phases, each its own branch/PR per the project's phased-PR workflow: full suite green before
push, wait for merge before starting the next phase.

## Phase 1 — single-level, synchronous workflows

**Data model** (new `workflow` package, mirrors `webhook`):
- `WorkflowDefinition` — `schemaInternalName` (required — actions reference that schema's properties),
  `name`, `triggerEventType` (`INSTANCE_CREATED` / `INSTANCE_UPDATED` / `PROPERTY_VALUE_CHANGED`;
  `INSTANCE_DELETED` excluded — no instance left to act on), `triggerPropertyInternalName` (required
  only for `PROPERTY_VALUE_CHANGED`), `active` flag.
- `WorkflowCondition` (0..n, AND-combined) — `propertyInternalName`, `operator` (`EQUALS`,
  `NOT_EQUALS`, `IS_NULL`, `IS_NOT_NULL`), `comparisonValue` (decoded via the same property-type
  decoding used elsewhere for property values). Deliberately *not* reusing `FormulaEvaluationService`
  / SpEL — its declared-dependency gate is CALCULATED-property-specific; a flat operator model is
  simpler and keeps conditions auditable without a formula parser.
- `WorkflowAction` (ordered, `sequenceIndex`) — ships with exactly one `actionType`: `UPDATE_PROPERTY`
  (`targetPropertyInternalName`, `value`). `actionType` is a discriminated column so more action types
  are additive later with no migration churn (see Phase 3).

**Trigger mechanism:**
- `WorkflowEventListener`, same shape as `WebhookEventListener`:
  `@TransactionalEventListener(phase = AFTER_COMMIT)` for the three event types,
  `@Transactional(propagation = REQUIRES_NEW)` — **not** `@Async`, since Phase 1 is explicitly
  synchronous/immediate and must finish before the original HTTP call returns (same post-commit
  transaction trick as `CalculatedPropertyRecomputeListener`, minus the `@Async`).
- Looks up active `WorkflowDefinition`s for the schema+trigger, evaluates conditions against the
  instance's current property values, and for each match runs its actions in `sequenceIndex` order
  via a new `WorkflowActionExecutor` that delegates `UPDATE_PROPERTY` to the existing `InstanceService`
  property-update path — so normal side effects (webhook dispatch, CALCULATED-property recompute)
  still happen for a workflow-driven change.

**Recursion guard (the part Phase 2 builds on):** a workflow action calling back into
`InstanceService` publishes a new `InstancePropertyValueChangedEvent`, which `WorkflowEventListener`
itself also listens for — unguarded, that's immediate self-recursion even for "single-level." Add a
`workflowDepth` field (default `0`) to the instance events; `WorkflowActionExecutor` publishes its
downstream update at `event.workflowDepth() + 1`; `WorkflowEventListener` ignores any event with
`workflowDepth() >= 1`. That hard cap *is* "single-level" — Phase 2 just makes the cap configurable
instead of fixed at 1.

**Admin surface:** CRUD REST endpoints for `WorkflowDefinition` (+ nested conditions/actions),
following `WebhookController`'s shape and validation style (`WebhookValidator` precedent →
`WorkflowValidator`: valid property/operator/value-type combos, valid action target property exists
and is writable, not CALCULATED).

**Suggested PR split:**
1. Domain + repository + migration.
2. Validator + CRUD controller.
3. `WorkflowEventListener` + `WorkflowActionExecutor` + depth-guarded events.
4. Integration tests (condition matching, action execution, non-`@Transactional` AFTER_COMMIT test
   per the webhook precedent, depth-guard regression test proving a workflow can't trigger itself).

## Phase 2 — workflow-triggers-workflow

- Replace the hard `>= 1` cutoff with a configurable `crm.workflow.max-chain-depth` (small default,
  e.g. 3–5).
- Add cycle detection *within* a chain, not just a depth cap: thread a `Set<Long> triggeredWorkflowIds`
  (or at minimum the originating workflow id) through the depth-tagged event so `A → B → A` is
  rejected even if still under the max depth, logged as a warning rather than thrown (consistent with
  the "best-effort per dependent" precedent in `CalculatedPropertyRecomputeListener` — one broken
  chain shouldn't abort the triggering write).
- Observability: since chains are harder to reason about than single-level, log the full trigger
  chain (workflow ids + depth) on each hop at `WARN` when a chain is truncated by the depth cap or
  cycle check, `DEBUG` otherwise.
- No schema/entity changes needed beyond this — Phase 1's `WorkflowDefinition`/`Condition`/`Action`
  model is unchanged; this phase is purely in event-propagation and guard logic.

**Suggested PR split:**
1. Depth cap becomes configurable + chain-id propagation.
2. Cycle detection + chain logging.
3. Integration tests for multi-hop chains, depth-cap truncation, and cycle rejection.

## Phase 3 — CUSTOM action (registered Spring bean handler)

Lets a workflow action invoke application-defined Java logic instead of (or alongside)
`UPDATE_PROPERTY` — e.g. "escalate an overdue deal." Deliberately **not** arbitrary script execution
(no embedded JS engine / sandboxing): a `CUSTOM` action can only reference a handler the dev team
already wrote, compiled, reviewed, and deployed as a Spring bean. True admin-authored scripting (e.g.
GraalVM-embedded JS) was considered and rejected for now — anyone who can edit a `WorkflowDefinition`
would effectively get code execution in the process, requiring heavy sandboxing (no host access,
memory/CPU/wall-clock limits, no I/O) for a self-service-scripting benefit nothing currently requires.

**Data model:**
- Extend `WorkflowAction.actionType` enum with `CUSTOM`.
- Add `handlerKey` (string, nullable — required only when `actionType = CUSTOM`) and reuse/extend the
  action's value storage for freeform `actionParams` (simplest: a JSON column decoded to
  `Map<String, String>`, matching the metadata model's existing "typed value as string, decoded by
  consumer" convention rather than inventing a new key/value child table).

**Execution:**
- New `WorkflowActionHandler` interface — `execute(WorkflowActionContext context)` — with
  `WorkflowActionContext` carrying schema name, instance id, current decoded property values, and the
  action's `actionParams`.
- `WorkflowActionExecutor` gets a `Map<String, WorkflowActionHandler>` (Spring's auto-populated
  bean-name → bean map) and, for a `CUSTOM` action, looks up `handlerKey` and calls `execute(...)`.
- Runs in the same transaction/synchronous flow as other actions in the sequence — no special async
  handling; a handler can do its own async dispatch internally if it needs to.
- Failure handling: a `CUSTOM` handler throwing aborts that workflow's *remaining* actions (unlike the
  recompute listener's best-effort-per-dependent — actions within one workflow are an ordered sequence
  where a later action may depend on an earlier one succeeding), but must not abort the triggering
  write or other workflows matched by the same event; catch at the per-workflow level in
  `WorkflowEventListener`, log, and continue to the next workflow.

**Validation:**
- `WorkflowValidator` checks at save-time that `handlerKey` resolves to a registered
  `WorkflowActionHandler` bean — reject unknown keys immediately rather than discovering it at trigger
  time.

**Suggested PR split:**
1. `actionType = CUSTOM` + `handlerKey`/`actionParams` columns + migration.
2. `WorkflowActionHandler` interface + executor wiring + validator check.
3. One sample handler + integration tests (handler invoked with correct context, unknown `handlerKey`
   rejected at save time, handler exception aborts only its own workflow's later actions).
