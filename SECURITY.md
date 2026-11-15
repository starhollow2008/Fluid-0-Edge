# Security Policy

## Supported development state

Fluid is currently a specification-first project. There are no released Android applications or production runtime components yet. Security reports about specifications, repository configuration, build workflows, and future implementation are still welcome.

## Reporting a vulnerability

**Do not report exploitable vulnerabilities in public GitHub issues or Discussions.**

Use GitHub's private vulnerability reporting feature for this repository (Security → Advisories → Report a vulnerability), if available. Include:
- affected component, file, commit, or workflow;
- impact and realistic attack prerequisites;
- minimal reproduction or proof of concept;
- potential mitigations, if known.

Do not include real personal data, credentials, access tokens, or data belonging to other people. If private vulnerability reporting is unavailable, use GitHub's repository-owner contact mechanism rather than publishing exploit details.

## Response and disclosure

Reports will be triaged for validity, impact, affected versions and reproducibility. Please allow time for investigation and a fix before public disclosure. Coordinated disclosure timing will be agreed with the reporter where practical.

## Security expectations

- Least privilege; permissions enforced by the service that owns the capability.
- No model may grant itself permissions or bypass user consent.
- No silent cloud fallback; network inference must be explicit and visible.
- Secrets must never be committed to source, issues, logs or CI artifacts.
- Large or sensitive payloads must use scoped Android content access, not broad shared storage.
- Security-sensitive operations require tests for denial, revocation, process death and malformed input.

This policy does not promise a particular response time or a security support window while the project is pre-release.
