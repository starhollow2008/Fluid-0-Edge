# Android Platform Integration Specification

## 1. Platform approach

Fluid is Android-native. Use Kotlin/Compose for application UI and native Android APIs for default roles and system integration. Do not use a web/PWA layer as the implementation foundation for launcher, IME, dialer or assistant services.

## 2. Application IDs and packaging

Canonical first-party application IDs, pre-publication status, API support policy, signing ownership and the device matrix are recorded in [ADR 0007](../adr/0007-android-application-identity-and-support-policy.md). The IDs use `app.fluid.*`; planned apps remain reserved and are not evidence of implemented APKs.

- `app.fluid.core` — implemented.
- `app.fluid.launcher` — reserved.
- `app.fluid.ai` — reserved installable AI control/runtime host; inference may initially be Core-managed.
- `app.fluid.keyboard` — initial native InputMethodService shell and editor test surface implemented; default-IME physical-device validation remains open.
- `app.fluid.capture` — initial CameraX preview/capability-discovery host implemented; physical-device preview and capability verification remain required before merge.
- `app.fluid.connect` — reserved.
- `app.fluid.files` — reserved.

Development fixtures use `app.fluid.sample.provider` and `app.fluid.sample.client`; they are not consumer applications.

## 3. Roles and system APIs

| System | Android mechanism | Notes |
|---|---|---|
| Launcher | Home role / HOME intent | Default home role eligibility and setup flow. |
| Keyboard | InputMethodService | Correct IME metadata, lifecycle and editor behavior. |
| Assistant | ROLE_ASSISTANT and VoiceInteractionService | Must implement the real assistant service contract; overlay alone is not equivalent. |
| Dialer | Default dialer role, InCallService and Telecom APIs | Must provide complete incoming/ongoing call UI. |
| SMS | Default SMS role and required receivers/providers/intent filters | Must satisfy role eligibility and SMS/MMS flows. |
| Camera | CameraX / Camera2 | Hardware capabilities vary. |
| Gallery/media | MediaStore, Photo Picker and scoped media permissions | A normal gallery app is not automatically the system gallery role. |
| Files | Storage Access Framework, MediaStore, content providers | Respect URI grants and scoped storage. |

Role availability and policy can vary by Android release, device, Play distribution requirements and OEM. Build a compatibility matrix rather than assuming every role can be claimed on every device.

## 4. Service lifecycle

Core service must remain lightweight and should not eagerly load AI models. Long-running inference belongs to a separately managed process/service path with explicit lifecycle, memory and foreground-service policy. Clients must tolerate disconnection and unavailable providers.

Use Android foreground-service types only where permitted and justified. Respect background execution limits, Doze, battery saver, thermal state and user stop actions.

## 5. IPC

Use Binder/AIDL for explicit contracts. Verify caller UID/package and signing identity. Keep binder payloads small; use content URIs/file descriptors for media. Long-running calls should return task IDs and provide progress/cancel interfaces. Do not expose arbitrary shell or unrestricted reflection endpoints.

## 6. Data ownership

Each app owns its domain records. Core owns shared preferences, registry metadata and cross-app policy. Use content providers or scoped capabilities for cross-app data access; do not create a duplicate global contact/message/media store.

## 7. Build and compatibility

- Use Android Gradle Plugin/Kotlin versions pinned in the version catalog.
- Ecosystem minSdk is 26 (Android 8.0); compileSdk follows the latest stable SDK supported by the pinned AGP, and targetSdk follows the latest stable API required by the intended distribution channel. See ADR 0007.
- Build baseline packages for ARM64. Optional native inference backends are runtime-detected; use CPU fallback where feasible and clearly disable inference where it is not. Core app workflows must not require AI.
- Test the declared minimum API and current target API; preview OS versions remain experimental until validated.
- Record exact physical device/OS evidence before marking a low/mid/high profile as verified.
- Android HOME, IME, assistant, dialer and SMS roles require their actual platform contracts and system role flow. Declined/unavailable roles must leave a usable fallback.
- Keep application IDs, signing ownership, certificate rotation and role eligibility in ADR 0007 before public distribution.

## 8. Validation matrix

Test at minimum:
- clean install and role selection;
- denied/revoked permissions;
- process death and service restart;
- orientation and multi-window where supported;
- navigation mode and display cutouts;
- software keyboard visible;
- battery saver and thermal pressure;
- low-memory device profile;
- accessibility, large fonts and reduced motion;
- default-handler removal/update behavior.

## 9. Acceptance criteria

- [x] Canonical application IDs and pre-publication status are recorded in ADR 0007.
- [x] minSdk/compileSdk/targetSdk policy and supported Android range are documented in ADR 0007.
- [x] Low/mid/high ARM64 profiles and CPU fallback expectations are documented; device certification remains evidence-gated.
- [x] HOME, IME, assistant, dialer and SMS eligibility/fallback contracts are documented.
- [x] Signing ownership and certificate rotation expectations are documented; no production key is claimed as configured.
- [ ] Each system's actual Android integration contract is implemented and validated before role request.
- [ ] App clients tolerate Core/service absence.
- [ ] Caller identity and permissions are checked at IPC boundary.
- [ ] AI inference is not initialized on app startup paths.
- [ ] A real-device/OEM compatibility matrix is maintained with physical evidence.
- [ ] System role setup and fallback states are tested.
