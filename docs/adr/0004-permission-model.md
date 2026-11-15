# ADR 0004: Capability-scoped permission model and enforcement location

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1, [CORE.md §6](../specs/CORE.md), [SECURITY-PRIVACY.md](../specs/SECURITY-PRIVACY.md)

## Context

Capabilities require authorization that is capability- and data-scoped, revocable, and immune to
manipulation by models, tool output or capability metadata. Android's own permission system
protects platform resources but knows nothing about Fluid capabilities.

## Decision

- **Two-layer checks, both inside the service:** (1) the Android permission backing a Fluid scope
  is verified against the *caller's* package via `PackageManager.checkPermission`; (2) the Fluid
  scope policy (`DENIED`, `ALLOW_ONCE`, `ALLOW_WHILE_IN_USE`, `ALLOW_PERSISTENT`) is evaluated from
  Core's private store. Both layers must pass; first failure wins.
- **Enforcement location:** `ScopeEnforcer` runs only in the Core service process, on every
  invocation, using `Binder.getCallingUid()`. The client SDK has no decision API — it surfaces
  typed `PERMISSION_DENIED` errors.
- **No grant API for callers:** the permission store's public surface is read/decision-only.
  Writes happen exclusively through Core's own UI (user gesture). A model cannot hold grants; the
  scope model has no concept of a grantee other than a package.
- **Foreground gating:** `ALLOW_WHILE_IN_USE` re-checks the caller's process importance at
  invocation time; background callers fail with `scope.background`.
- **Audit:** every decision emits a redacted audit event (`authorization.audit`) carrying only
  caller class, decision and stable reason code — no package names, arguments or labels. Audit is
  publish-only: it cannot influence later decisions.

Alternatives: client-side pre-checks only (rejected: trivially bypassed, violates CORE.md §5);
permission decisions delegated to providers (rejected: providers would self-authorize);
model-facing permission store (rejected by design: grants attach to packages, never to models).

## Consequences

- Adding a new scope requires mapping it to (or explicitly excluding) an Android permission in the
  service's permission store.
- `ALLOW_ONCE` consumption is service-owned; clients cannot replay a consumed grant.
- Audit streams are bounded by the event hub (drop-oldest per subscriber).

## Validation

- `ScopeEnforcerTest` covers: unverified caller rejection, Android-permission miss with a Fluid
  grant present, denied scope, foreground/background split for `ALLOW_WHILE_IN_USE`, consumed
  single-use grants, unenabled third-party providers, and redaction of messages/codes.
