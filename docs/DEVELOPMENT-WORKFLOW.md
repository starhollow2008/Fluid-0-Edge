# GitHub-driven development workflow

## Policy

> [!IMPORTANT]
> **POLICY — one issue, one branch, one pull request.** Never implement issue work directly on `main`. An issue is complete only after its PR passes required checks, is merged, and GitHub closes the issue through the PR closing keyword.

## Required sequence

1. Select one open implementation issue and read its acceptance criteria, linked specifications and dependencies.
2. Start from the current `main` commit.
3. Create `issue-<number>-<short-slug>`; never reuse a branch for another issue.
4. Keep the implementation scoped to that issue. Split broader work into child issues.
5. Open one PR to `main` and include exactly one standalone closing line, e.g. `Closes #97`.
6. Pass the policy check named **Issue branch and PR linkage**, build and test checks, plus emulator/UI/gallery checks required by the issue.
7. Merge only after required checks pass. GitHub closes the linked issue when the PR merges; do not manually close it beforehand.
8. Verify the merge on `main`, issue state and post-merge CI. Link the relevant CI run and artifacts in the issue/PR.

## Branch and PR format

- Branch: `issue-97-pr-policy-gate`
- Base: `main`
- PR closing line: `Closes #97`
- One issue, one branch and one PR. Do not combine unrelated issues in a single PR.
- A PR with multiple closing references fails the metadata gate to avoid accidentally closing unrelated issues.

The PR policy checker is implemented in `.github/scripts/check-pr-policy.mjs` and tested with Node's built-in test runner. Its required-check candidate name is **Issue branch and PR linkage**.

## Required repository settings

A workflow check is only a reported status until a repository ruleset makes it required. A repository administrator must configure a ruleset for `main`:

- Require a pull request before merging.
- Require status checks: **Issue branch and PR linkage** and **Build and test Android modules**.
- Add **Android emulator smoke tests** and related gallery/UI checks as required once those jobs exist.
- Require the branch to be up to date before merging if practical.
- Disable or tightly control bypass for administrators and automation identities.
- Keep force-push and branch deletion restricted.

The connected GitHub actions used by automation may not have administration-write permission. Report clearly if the ruleset has not been configured; never claim UI-enforced branch protection merely because the check workflow exists.

## Verification evidence

Use GitHub Actions run links. Keep APK, unit/instrumentation test results, emulator logs, UI hierarchy and screenshot gallery as commit-labelled artifacts. A screenshot proves what was rendered at capture time; it does not replace a functional test or physical-device validation for hardware-dependent behavior.

## Release flow

Beta releases use immutable `vMAJOR.MINOR.PATCH-beta.N` tags. The initial beta target is `v0.0.0-beta.1`. A beta must be produced from the exact `main` commit that passed required build, test and emulator checks. Release APKs remain unsigned validation artifacts until a separate signing process is designed.
