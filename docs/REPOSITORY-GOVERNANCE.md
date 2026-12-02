# GitHub repository setup and governance

This document records the intended GitHub configuration for **Fluid-0-Edge**. Repository files and the Pages branch can be prepared in Git; GitHub account/repository settings that are not exposed through the connected GitHub integration are explicitly marked as pending.

## Issue forms

The issue chooser provides these structured forms:

- **Bug report** — reproducible defects, environment, expected/actual behavior, and redacted evidence.
- **Feature or system proposal** — user need, proposed behavior, architectural boundaries, alternatives, and acceptance criteria.
- **Documentation improvement** — missing, unclear, outdated, or broken documentation.
- **Engineering or maintenance task** — one bounded deliverable with acceptance and validation criteria.

The existing pull-request template and `.github/workflows/pull-request-policy.yml` remain authoritative for implementation PRs. Keep one issue per branch and PR, use `issue-<number>-<short-slug>` branch names, and include exactly one matching `Closes #<number>` line.

## Main branch ruleset

Import [`.github/rulesets/main-branch.json`](../.github/rulesets/main-branch.json) from:

**Repository Settings → Rules → Rulesets → New ruleset → Import a ruleset**

Review the imported values before creating the ruleset. It targets only `refs/heads/main` and is designed to:

- require changes to arrive through a pull request;
- require the Android build/test job and the issue-branch policy job;
- require review conversations to be resolved;
- prevent branch deletion and force pushes;
- allow the repository's existing merge methods;
- require zero approving reviews, so a single-maintainer repository does not deadlock on self-approval;
- use loose status checks (the branch need not be rebased onto the latest `main` just to merge).

The required status-check names are the GitHub Actions job names in the existing workflows:

| Check | Workflow |
|---|---|
| `Build and test Android modules` | `Android APK builds` |
| `Validate issue branch and closing reference` | `Pull request policy` |

If GitHub does not recognize a check during import, create the ruleset after both workflows have reported at least one check run, then select the exact check names shown in the ruleset UI.

### Legacy branch protection equivalent

If using **Settings → Branches → Add branch protection rule** instead of the ruleset, target `main` and enable:

- Require a pull request before merging.
- Require the two status checks listed above.
- Require conversation resolution.
- Do not require approvals (the repository currently has a single maintainer).
- Do not require branches to be up to date before merging.
- Do not allow force pushes or branch deletion.

Prefer one canonical protection mechanism. If both a ruleset and a legacy protection rule target `main`, GitHub combines them and the more restrictive requirements apply; avoid accidentally introducing an approval or up-to-date requirement that blocks the intended workflow.

## Wiki

GitHub Wikis are separate from the repository's `main` branch. Enable **Wiki** under:

**Settings → General → Features → Wikis**

A starter home page is kept in [`wiki-seed/Home.md`](../wiki-seed/Home.md). Once the Wiki feature is enabled, create/push that page to the repository's Wiki (the separate `<repository>.wiki.git` remote). Keep detailed technical specifications in `docs/` as the canonical, version-controlled source; the Wiki should be a navigational and contributor-friendly layer, not a second copy that can drift.

## Social preview

Set the repository's social preview under:

**Settings → General → Social preview → Edit**

Use a 1280 × 640 PNG or JPEG with the Fluid name, a concise project description, and adequate contrast around the center where cards may be cropped. This connection cannot upload or assign the repository's social-preview image, so that final upload remains a GitHub UI action.

## GitHub Pages

A standalone static site is prepared on the `Pages` branch. The branch contains only the website, not the Android project source tree.

Enable publishing under:

**Settings → Pages → Build and deployment**

Select **Deploy from a branch**, branch **`Pages`**, folder **`/(root)`**, then save. The expected project-site URL is:

https://starhollow2008.github.io/Fluid-0-Edge/

The site may take a few minutes to appear after publishing is enabled. Its source is the root `index.html` on the `Pages` branch.

## Settings checklist

- [ ] Enable Wiki in repository Features.
- [ ] Import and activate `main-branch.json` in Rulesets.
- [ ] Confirm the two required check names are recognized.
- [ ] Confirm the equivalent main protection settings, without adding stricter duplicate requirements.
- [ ] Upload the social-preview image in General → Social preview.
- [ ] Set Pages source to `Pages` / `/(root)`.
- [ ] Verify the published site and Wiki after enabling them.

## Maintenance notes

- Keep the branch count manageable; delete short-lived issue branches after their PRs merge.
- Keep CI check requirements aligned with actual workflow job names when workflows are renamed.
- Review the ruleset whenever merge methods, issue-branch naming, or CI workflows change.
- Repository settings are not represented by files alone: a checked-in JSON ruleset is an importable configuration, not an active ruleset until imported and created in GitHub.
