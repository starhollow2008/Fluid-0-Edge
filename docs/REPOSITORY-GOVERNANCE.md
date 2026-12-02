# GitHub repository setup and governance

This document records the intended GitHub configuration for **Fluid-0-Edge**, including which settings have been applied and what still needs a manual upload.

## Issue forms

The issue chooser provides these structured forms:

- **Bug report** — reproducible defects, environment, expected/actual behavior, and redacted evidence.
- **Feature or system proposal** — user need, proposed behavior, architectural boundaries, alternatives, and acceptance criteria.
- **Documentation improvement** — missing, unclear, outdated, or broken documentation.
- **Engineering or maintenance task** — one bounded deliverable with acceptance and validation criteria.

The existing pull-request template and `.github/workflows/pull-request-policy.yml` remain authoritative for implementation PRs. Keep one issue per branch and PR, use `issue-<number>-<short-slug>` branch names, and include exactly one matching `Closes #<number>` line.

## Main branch ruleset

<badge>Active</badge> The **Protect main** ruleset is active and targets only `refs/heads/main`. Its importable source is [`.github/rulesets/main-branch.json`](../.github/rulesets/main-branch.json).

The ruleset:

- requires changes to arrive through a pull request;
- requires the Android build/test job and the issue-branch policy job;
- requires review conversations to be resolved;
- prevents branch deletion and force pushes;
- allows the repository's existing merge methods;
- requires zero approving reviews, so a single-maintainer repository does not deadlock on self-approval;
- uses loose status checks (the branch need not be rebased onto the latest `main` just to merge).

The active required status-check names are:

| Check | Workflow |
|---|---|
| `Build and test Android modules` | `Android APK builds` |
| `Validate issue branch and closing reference` | `Pull request policy` |

If recreating the ruleset, import the JSON from **Repository Settings → Rules → Rulesets → New ruleset → Import a ruleset**, review the values, and create it. The JSON file is a configuration source; the live ruleset is managed by GitHub.

## Legacy branch protection

<badge>Active</badge> Legacy branch protection is also configured on `main` with the same requirements: the same two status checks, loose status checks, required PRs, conversation resolution, zero required approvals, admin enforcement, and no force pushes or deletions.

GitHub combines rulesets and branch protection that target the same branch. Keep these two configurations aligned if either is changed; otherwise the most restrictive overlapping requirement applies. The ruleset is the canonical configuration source.

## Wiki

<badge>Enabled</badge> The repository's Wiki feature is enabled under **Settings → General → Features**.

A starter home page is kept in [`wiki-seed/Home.md`](../wiki-seed/Home.md). The separate Wiki repository has not yet been initialized with a page, so the seed still needs to be published as the first Wiki page. Open the repository's **Wiki** tab, create the first page named `Home`, and paste the seed content. Keep detailed technical specifications in `docs/` as the canonical, version-controlled source; the Wiki should be a navigational and contributor-friendly layer, not a second copy that can drift.

## Social preview

<badge color="warning">Upload pending</badge> Set the repository's social preview under **Settings → General → Social preview → Edit**.

A 1280 × 640 PNG is prepared for this repository. Upload the attached `fluid-0-edge-social-preview.png` image from the setup conversation. GitHub recommends PNG, JPG, or GIF under 1 MB, with 1280 × 640 pixels for best display. GitHub does not expose a supported public API for setting this image, so the upload must be performed in the web UI.

## GitHub Pages

<badge>Configured</badge> GitHub Pages is configured to deploy from the `Pages` branch at `/(root)` using the legacy branch publisher, with HTTPS enforcement enabled. The branch contains only the static website, not the Android project source tree.

Expected project-site URL:

https://starhollow2008.github.io/Fluid-0-Edge/

The initial Pages build was reported as `building` immediately after configuration. Verify that the deployment finishes successfully and the site loads at the URL above.

## Verified settings checklist

- [x] Wiki feature enabled.
- [x] Active `Protect main` ruleset targeting `main`.
- [x] Required checks recognized: Android build/test and PR policy.
- [x] Legacy branch protection configured on `main`.
- [x] Pages source set to `Pages` / `/(root)`, HTTPS enforced.
- [ ] Publish `wiki-seed/Home.md` as the first Wiki page.
- [ ] Upload the social-preview image in General → Social preview.
- [ ] Verify the first Pages deployment and public site.

## Maintenance notes

- Keep the branch count manageable; delete short-lived issue branches after their PRs merge.
- Keep CI check requirements aligned with actual workflow job names when workflows are renamed.
- Review the ruleset whenever merge methods, issue-branch naming, or CI workflows change.
- Repository settings are live GitHub configuration, not files alone; keep the JSON source and these notes aligned with the actual settings.
