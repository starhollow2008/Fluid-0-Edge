# ADR 0005: Event system — envelopes, bounded delivery and reconciliation

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1, [CORE.md §7](../specs/CORE.md)

## Context

Applications need notifications about capability availability, model state and platform changes.
An unbounded global log or a slow-subscriber block would create memory growth and head-of-line
blocking in the Core service; events that carry secrets would leak data across trust boundaries.

## Decision

- **Envelope:** versioned, typed (`type` + `ContractVersion`), with per-type monotonically
  increasing `sequence` for gap detection. Payloads are small string maps validated against
  `PayloadLimits` (≤128 entries, ≤8 KiB per value). Events are notifications, never commands.
- **Redaction by construction:** well-known event factories (`AuditEventFactory`,
  `CapabilityRegistry.availabilityEvent`) emit stable codes only; no user content, labels,
  fingerprints or package names beyond classification.
- **Bounded delivery (`EventHub`):** each subscription gets a fixed 64-entry queue with
  drop-oldest semantics plus a `events.dropped` counter; publishers never block. A dead sink
  (dead Binder) deactivates the subscription on first failed delivery.
- **Lifecycle awareness:** subscriptions exist only while the client is started; clients bind in
  `onStart`, unbind in `onStop`. The client buffers at most 32 recent events.
- **Reconciliation without a replay log:** clients track last-seen sequence per type
  (`EventReconciler`); a gap triggers a state query (capability list refresh), not event replay.
  After reconnect, sequence tracking resets because sequence scopes to the service process
  lifetime.

Alternatives: broadcast intents (unbounded, no identity/permission filtering per subscriber);
Room-backed event log (unbounded growth risk, replay complexity); unbounded per-subscriber queues
(rejected: OOM under a stalled UI thread).

## Consequences

- Slow subscribers lose old events (visible via the dropped counter) rather than crashing Core;
  correctness comes from state queries, so event loss is a latency hit, not a correctness bug.
- Sequence gaps are actionable: they mean "refresh state", nothing else.
- Payload additions are minor-version changes; consumers must ignore unknown fields (enforced by
  the wire codec).

## Validation

- `EventHubTest`: type filtering, bounded queue behavior, dead-sink deactivation, filter bounds,
  empty-filter no-delivery.
- `EventReconcilerTest`: continuous streams, gap detection, reset after reconnect, per-type
  independence, audit payload redaction.
