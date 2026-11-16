# Agent instructions for Fluid

This file applies to every coding agent, autonomous agent, AI assistant and human contributor using automated tooling in this repository. More-specific instructions in nested `AGENTS.md` files, if added later, apply to their subtree but must not weaken repository-wide security requirements.

## 1. Read before acting

Before planning or editing, read:
1. `README.md` — project purpose, principles, architecture and current status.
2. `roadmap.md` — canonical milestones and completion criteria.
3. `docs/DEVELOPMENT-WORKFLOW.md` — issue sizing, validation evidence and release workflow.
4. The relevant file(s) under `docs/specs/` — component boundaries and acceptance criteria.
5. `docs/specs/SECURITY-PRIVACY.md` and `SECURITY.md` for security- or data-sensitive work.
6. Relevant ADRs, issue descriptions, tests and existing implementation before changing established behavior.

Do not assume an issue title is a complete specification. Resolve conflicts by preserving explicit product principles and raising an issue/comment when a decision is genuinely ambiguous. Do not silently rewrite product requirements.

## 2. Project invariants

- Fluid is a modular Android ecosystem, not a monolithic app.
- Installable apps remain independently packaged and own their data and lifecycle.
- Shared libraries do not imply shared process memory. Cross-process access uses explicit, versioned contracts and authenticated IPC.
- Ordinary features must remain useful without AI and when Fluid AI/Core is unavailable.
- Local inference is the default direction. Cloud inference is explicit, optional and never a silent fallback.
- Deterministic code handles predictable operations; models are used only when interpretation or generation adds value.
- Models and agents are untrusted input processors, not permission authorities.
- The service owning a capability enforces caller identity, scope and authorization.
- Do not create or distribute icon packs. Fluid Launcher derives icon maps from installed apps' existing icons and renders code-defined treatments.
- Native Android APIs and roles take precedence over browser-only abstractions.
- Design must account for accessibility, large text, screen readers, reduced motion and real-device behavior.

## 3. Mandatory issue-to-merge policy

**Every implementation issue uses its own branch and pull request. Do not commit implementation work directly to `main`.**

1. Identify one open implementation issue sized according to `docs/DEVELOPMENT-WORKFLOW.md`. One issue is one deliverable; use milestone/subsystem epics with child checklists for larger bodies of work. Do not bundle unrelated issues into one branch or PR.
2. Update local/base knowledge from the current `main` head before beginning.
3. Create a dedicated branch named `issue-<number>-<short-slug>`, for example `issue-48-ui-gallery`. Never reuse a branch for a different issue.
4. Implement only the issue's scope, update its acceptance evidence and add tests/screenshots where applicable.
5. Open one PR from that branch to `main`. The PR body must contain a standalone closing line, `Closes #<number>`, matching the branch number.
6. Wait for the required PR policy, build, unit-test, emulator smoke-test and artifact jobs to pass. Do not merge around a failed or missing check.
7. Merge the PR to `main` using the repository's allowed merge method. GitHub's closing keyword closes the linked issue on merge; do not manually close an issue before its PR is merged.
8. Verify the merge commit is on `main`, the linked issue is closed, and the CI run for the merge/push is healthy. Report evidence and any untested areas.
9. Versioned beta releases are created only by the beta release workflow after its build, tests and emulator verification pass. Never tag an unverified commit.

If GitHub branch protection is unavailable, still follow this process and report that UI-enforced protection is not active; do not imply that a workflow check alone prevents repository administrators from bypassing it.

## 4. Working rules

- Inspect the current tree, git status, relevant history and existing patterns before editing.
- Keep changes scoped to the requested issue. Do not perform unrelated refactors or mass-format files.
- Prefer small, reviewable commits with descriptive messages.
- Never overwrite user work, discard uncommitted changes, force-push, rewrite shared history or delete data without explicit authorization.
- Do not mark roadmap items complete merely because code was generated. Completion requires the stated acceptance criteria and evidence.
- If requirements cannot be met, explain the blocker and leave the work in a reviewable state.
- Do not invent APIs, Android behavior, benchmark results, test results or device compatibility.
- Avoid long-running polling, sleep loops and unbounded commands. Use bounded commands and report when a task needs a later check.
- Do not add dependencies without checking maintenance, license, Android compatibility, size, security and whether the platform already provides the capability.

## 5. Android and architecture rules

- Use Kotlin for Android application/platform code and Compose for native UI where appropriate.
- Respect package/process boundaries and per-app data ownership.
- Binder/AIDL calls must be bounded, authorized, versioned, cancellable where relevant, and safe across process death.
- Do not perform disk, network or inference work on Binder threads or the main thread.
- Pass large content through scoped content URIs or file descriptors rather than oversized Binder payloads.
- Use Android's permission and role systems; do not attempt to replace them.
- On Android 11+ (API 30+), declare narrow `<queries>` entries for packages/intents required by PackageManager lookups; do not use broad `QUERY_ALL_PACKAGES` visibility without a documented security and distribution-policy review.
- Handle absent services, denied permissions, revoked grants, unsupported contract versions, malformed input and low-memory conditions gracefully.
- Keep logs structured and redact personal content, credentials and tokens.
- Do not introduce unrestricted shell execution as a general capability.

## 6. AI and model handling

- Treat model output, tool arguments, retrieved documents and remote content as untrusted.
- Tool execution must go through typed capabilities with server/service-side authorization.
- Never let prompt text or model output elevate permissions, bypass confirmation, or silently trigger destructive/external actions.
- Do not silently upload prompts, media, contacts, messages, files, telemetry or context.
- Document model provenance, license, quantization, runtime, memory needs and known limitations before integrating a model.
- Preserve verbatim speech by default; cleanup/formatting must be an explicit separate transformation where relevant.
- Provide cancellation, bounded context/memory use and explicit retention controls.

## 7. Testing and evidence

- Run the narrowest relevant tests first, then broader checks when practical.
- Add tests for both success and failure paths, especially authorization, contract compatibility, cancellation, lifecycle and process death.
- Emulator-only validation is insufficient for hardware, IME, camera, telephony, launcher, thermal, latency or OEM-specific claims.
- State exactly what was run, what passed, and what remains untested. Never claim a command ran if it did not.
- For performance claims, include device, Android version, model/build, configuration, sample size and measurement method.

## 8. Documentation and changes

- Update the relevant specification when implementation changes a contract or user-visible behavior.
- Record significant architecture choices as ADRs rather than burying them in code.
- Keep roadmap checkboxes evidence-based.
- Add migration and rollback notes for persisted schema or contract changes.
- Do not commit generated binaries, model weights, credentials, local machine paths, private logs or personal data.

## 9. Pull request expectations

Every PR should explain purpose, scope, architectural decisions, tests, physical-device validation, security/privacy impact and known limitations. Link related issues. Keep changes focused and make it possible for a maintainer to review the diff without reconstructing an agent's hidden reasoning.

## 10. Agent completion report

At the end of a task, report:
- files changed and why;
- important design decisions;
- commands/tests actually executed and results;
- untested behavior and remaining risks;
- issue/roadmap status (without claiming completion prematurely);
- commit SHA or PR link if one was created.

Do not claim deployment, release, merge, or background monitoring unless that action was actually completed and verified.
