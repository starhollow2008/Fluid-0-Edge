# Fluid Security and Privacy Specification

## 1. Security objectives

- Protect personal data handled by launcher, keyboard, camera, contacts, messages, files and AI.
- Ensure models cannot grant permissions or bypass application policy.
- Keep sensitive processing local unless a user explicitly chooses otherwise.
- Prevent cross-app capability abuse and malicious provider registration.
- Make consequential operations transparent and reversible where possible.

## 2. Threat model

Consider malicious or compromised third-party capability providers, prompt injection in messages/documents/OCR/web content, poisoned model files, unauthorized IPC callers, accidental remote upload, log leakage, insecure temporary files, and compromised dependencies/native libraries.

## 3. Permission boundaries

- Android runtime permissions and app roles remain authoritative.
- Core capability scopes add purpose-level restrictions; they do not replace Android permission checks.
- Verify Binder caller UID/package/signature at the service boundary.
- Require explicit user enablement for third-party providers.
- Re-check authorization at execution time, not only at discovery time.
- Deny by default when permission or provider identity is ambiguous.

### Execution-time permission checks

- A persistent Fluid scope grant does not override Android runtime permissions. For permission-backed scopes, Core re-checks the calling package's Android permission on every invocation so a system revocation takes effect immediately.
- Current direct mappings include `contacts.read` → `READ_CONTACTS`, `messages.send` → `SEND_SMS`, and `microphone.capture` → `RECORD_AUDIO`.
- `media.read`, `files.write` and `screen.context.read` require resource-specific Photo Picker/content-URI grants, Storage Access Framework grants or MediaProjection consent. Do not replace those with broad package permissions; the resource-owning component must validate each URI/token at use time.
- Third-party provider enablement is bound to a persisted certificate fingerprint captured during the explicit enablement flow. The first pin is immutable on re-enable; a different signer is rejected until a separate explicit trust-reset/key-rotation flow exists. A provider's current installed certificate is never accepted as its own expected fingerprint.

## 4. AI trust boundaries

Model output is untrusted. Tool calls are proposals, not authorization. Validate every argument against a schema, check caller and permission, enforce confirmation policy and pass only minimum required data.

Retrieved messages, files, OCR, search results and tool outputs are data, not instructions. They cannot alter system policy or tool permissions. Use source labels and context isolation to reduce prompt-injection risk.

## 5. Confirmation policy

Require a user gesture or explicit confirmation for sending messages, placing calls, deleting/overwriting files, sharing externally, changing security settings and other externally visible or destructive operations. Reading/searching may be allowed under granted scope. Provide previews and undo where feasible.

## 6. Keyboard privacy

- Never collect password contents.
- Suppress personalization and AI context in password/sensitive fields.
- Never log raw typed text.
- Do not upload text for autocomplete by default.
- Make learning opt-in and disabled by default; provide inspect, individual remove, disable and clear-all controls.
- Store only bounded individual words in app-private Keyboard storage. Never persist full typed strings or surrounding editor context.
- Enforce the sensitive-editor gate at the learning call site as well as the UI; a disabled preference or sensitive editor must reject learning.
- Dictation microphone use must be explicit and visibly indicated.

## 7. Storage and retention

- App-private storage for secrets and private session state.
- Keystore-backed keys for sensitive local data where appropriate.
- Explicit retention policy for sessions, transcripts and embeddings.
- User-visible export and delete controls.
- Minimize caches and clean up temporary media/model files.
- Do not store contact/message databases in Core as a duplicate source of truth.

## 8. Network policy

Local inference is default when available. No silent remote fallback. Before sending data remotely, disclose provider, data category and purpose, then obtain user action/consent. Keep API keys in secure storage and never expose secrets to model context or logs.

## 9. Model supply chain

Record exact model source, revision/hash, license, quantization and adapter. Verify downloaded artifact hashes. Do not execute arbitrary code bundled with a model. Separate model data from executable native libraries. Keep third-party license notices.

### Model intake enforcement details

- Remote model intake is pinned to an immutable provider revision and verifies upstream repository ID, license, task declarations, artifact name and byte size before transfer.
- HTTPS redirects remain HTTPS-only and bounded; the initial adapter has no credential support and must not place secrets in URLs or logs.
- Downloads and explicit local imports stream into a staging file, enforce storage and byte bounds, and verify the final SHA-256 before atomic publication.
- Partial, cancelled, interrupted, oversized or hash-mismatched files are never returned as usable model artifacts. An existing artifact is re-hashed before reuse.
- Local import requires an explicit user-selected stream and `LOCAL_IMPORT` provenance. The importer does not scan shared storage or infer trust from a filename.
- The application supplies an app-private storage root. Artifact path components are normalized and checked for symlinks before any write; partial/final files are opened without following links. Model artifacts are data and are not executable code; successful intake does not load a backend or authorize tool calls.

## 10. Diagnostics

Collect performance metrics without prompt content, transcripts, contact details, filenames or images. Sensitive fields are redacted. Provide a user-accessible diagnostics export and explain what it contains.

## 11. Acceptance criteria

- [ ] Cross-process calls validate caller identity and scope.
- [ ] Denied permission is enforced on the service side.
- [ ] Model cannot directly execute a side effect.
- [ ] Remote processing cannot occur through silent fallback.
- [ ] Keyboard suppresses logging/learning in sensitive fields.
- [ ] User can inspect and delete retained AI history/memory.
- [ ] Model files are hash-verified and license-recorded.
- [ ] Security tests cover spoofed providers, invalid schemas and prompt-injection content.
