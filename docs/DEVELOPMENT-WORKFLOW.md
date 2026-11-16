# Fluid development workflow and task sizing

This document defines how milestone epics, implementation issues, branches, pull requests, CI evidence and releases fit together.

## 1. Issue hierarchy

Use two levels where practical:

- **Milestone epic:** tracks the user-visible system or product outcome. It owns the exit criteria and links its implementation issues.
- **Implementation issue:** one independently reviewable deliverable that can normally be completed in one branch and one PR. A subsystem epic may itself contain child issues if its work is still too broad.

A milestone epic is not a catch-all coding ticket. Its implementation checklist is the canonical work breakdown. Keep source specifications and acceptance criteria on the relevant implementation issues.

## 2. Sizing an implementation issue

A well-sized issue normally has:

- one primary outcome and one owning app/module/contract;
- roughly 2–6 concrete acceptance checks;
- explicit dependencies, with no circular dependency graph;
- success and failure-path test expectations;
- a reproducible validation method and required evidence;
- an independently reviewable diff.

Split an issue when it combines independent modules, unrelated user journeys, platform roles, or work that could be merged and validated separately. Prefer vertical slices that produce a testable outcome over tickets such as “implement all of AI” or “finish the app.”

Keep integration work as its own ticket when it genuinely crosses subsystem boundaries. Do not split trivial mechanical changes into meaningless tickets.

## 3. Required implementation lifecycle

Every implementation issue follows:

`open issue → issue-<number>-<short-slug> branch → focused PR → required CI → merge to main → automatic issue closure`

Branch names use `issue-<number>-<short-slug>`. Each branch and PR belongs to one issue. The PR body contains exactly one standalone closing line such as `Closes #52`; the number must match the issue number encoded in the branch.

Do not push implementation commits directly to `main`, reuse branches across issues, merge around failed checks, or manually close an incomplete issue. Merge the PR only after required checks pass; GitHub closes the linked issue on merge.

The repository's PR policy workflow validates branch naming, issue state and matching closing reference. Repository administrators must also configure a GitHub branch-protection ruleset requiring the policy/build checks where available; the workflow check alone does not prevent an administrator from bypassing merge requirements.

## 4. Validation evidence expected by task type

### Build and Kotlin/API changes
- Debug and release build.
- Debug and release unit tests.
- Relevant instrumentation tests.
- Test report artifact and commit SHA.

### App/UI changes
- Emulator install and launch of the affected app.
- Foreground package and expected UI state verification.
- PNG screenshots and UIAutomator hierarchy evidence in the Fluid UI Gallery.
- Test logs, device/API metadata and a failure result when expectations are not met.

### Hardware/platform role changes
Emulator evidence is only smoke coverage. Camera, IME, dialer/telephony, SMS, physical touch, OEM-specific, battery and thermal claims require physical-device evidence on the relevant hardware.

### AI/runtime changes
Record exact model ID/revision/hash/license, backend, quantization, device profile, memory/latency measurements, privacy/network policy and cancellation behavior. Never present model-name compatibility as proven without an actual runtime test.

All reports distinguish passed, failed, skipped and untested checks. Upload artifacts even on a failed UI job when partial evidence exists, but never treat an artifact upload as a test pass.

## 5. Fluid UI Gallery

The Android APK workflow captures current app screens on a declared API 35 emulator. The gallery artifact contains:
- `index.html` for browsing screenshots;
- PNG screenshots;
- UIAutomator hierarchy XML;
- `gallery.json` and `test-results.json` with commit/device/API metadata;
- crash-buffer evidence.

The gallery is a UI/app smoke test. It is not proof of camera hardware, telephony, default IME behavior, thermal performance, OEM compatibility or physical touch quality.

Add a screen to `scripts/ci/ui-gallery-apps.json` once an app has a stable launchable surface. Add deterministic flows for safe interactions; avoid fixed coordinates when UIAutomator can discover the target.

## 6. Beta tags and releases

Beta releases are created only through the **Fluid beta release** workflow after build, unit-test and emulator/gallery verification succeeds.

The first tag is `v0.0.0-beta.1`, described as a **Foundation Preview** rather than a consumer-ready ecosystem beta. The release notes must state which apps are actually implemented, list known limitations, and distinguish debug from unsigned release APKs.

Ordinary CI does not use signing secrets. Release first-party provider trust remains deny-all unless correct release signing-certificate pins are configured. Do not publish a package as a production-signed build unless its signing identity is actually verified.

## 7. Completion report

Each implementation PR reports:
1. issue and branch/PR links;
2. files/modules changed;
3. tests/build commands actually executed;
4. emulator screenshots/test artifacts and physical-device evidence where required;
5. security/privacy impact;
6. known limitations and follow-up issues;
7. merge commit and issue-closure verification.

A successful compile is not a completed feature. The issue's acceptance criteria and relevant milestone exit conditions determine completion.
