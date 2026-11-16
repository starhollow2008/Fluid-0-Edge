# Contributing to Fluid

Fluid is specification-first. Before implementing a subsystem, read its specification under `docs/specs/` and the repository security/privacy requirements. Use [the development workflow](docs/DEVELOPMENT-WORKFLOW.md) to size implementation issues and understand required evidence.

## Change process

1. Identify one open GitHub issue with explicit acceptance criteria.
2. Create a dedicated branch from the latest `main`: `issue-<number>-<short-slug>`.
3. Keep the branch and PR scoped to that single issue.
4. Update the relevant specification when behavior, API boundaries or assumptions change.
5. Add tests for permission boundaries, lifecycle behavior and failure states—not only the happy path.
6. Record architecture-changing decisions as ADRs under `docs/adr/`.
7. Verify build, unit tests, emulator smoke tests, screenshots and relevant physical-device behavior before requesting merge.
8. Open a PR to `main` with a standalone `Closes #<number>` line matching the branch and issue.
9. Merge only after required checks pass. GitHub closes the linked issue on merge; never close it before the PR is merged.
10. Verify the merge commit and issue state after merge. Never push implementation commits directly to `main`.

## Branch and PR policy

- One issue, one dedicated `issue-<number>-<slug>` branch, one focused PR.
- Do not combine unrelated issues or re-use a feature branch for another issue.
- PRs target `main` and contain `Closes #<number>`.
- Wait for PR policy, build, unit, emulator/UI and artifact checks to pass before merging.
- Issue closure happens through the merged PR's closing keyword, not by manually closing an incomplete issue.
- Release tags are produced by the verified beta-release workflow, not from an untested local commit.

## Engineering rules

- Keep applications independently installable and updateable.
- Do not make ordinary application functionality depend on AI availability.
- Do not introduce silent network fallback or hidden data collection.
- Keep Android permissions and service-side capability authorization authoritative.
- Do not expose backend-specific inference APIs to application modules.
- Keep IPC schemas versioned and payloads bounded.
- Never log raw keyboard input, transcripts, message contents or secrets.
- Use real-device tests for touch feel, camera, IME, telecom and lifecycle behavior.

## Documentation

Specifications describe intended behavior, not proof of implementation. Mark unverified compatibility assumptions as open questions. Performance targets must be reported with device, OS version, model/backend, thermal state and measurement method.

## License

The repository is licensed under Apache License 2.0; see [`LICENSE`](LICENSE). This license applies to Fluid repository material unless a file or directory states otherwise. Third-party model weights, native libraries, fonts, datasets and other assets retain their own licenses and must be reviewed individually.
