# Contributing to Fluid

Fluid is specification-first. Before implementing a subsystem, read its specification under `docs/specs/` and the repository security/privacy requirements.

## Change process

1. Open or identify an issue describing the expected behavior and acceptance criteria.
2. Keep changes focused on one subsystem or contract.
3. Update the relevant specification when behavior, API boundaries or assumptions change.
4. Add tests for permission boundaries, lifecycle behavior and failure states—not only the happy path.
5. Record architecture-changing decisions as ADRs under `docs/adr/`.
6. Verify build, tests, lint and relevant physical-device behavior before marking work complete.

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
