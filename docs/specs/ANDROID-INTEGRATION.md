# Android Platform Integration Specification

## 1. Platform approach

Fluid is Android-native. Use Kotlin/Compose for application UI and native Android APIs for default roles and system integration. Do not use a web/PWA layer as the implementation foundation for launcher, IME, dialer or assistant services.

## 2. Proposed packages

Application IDs are provisional and must be confirmed before publishing. Suggested namespace: `app.fluid.*`.

- `app.fluid.core`
- `app.fluid.launcher`
- `app.fluid.ai` (may initially ship as a Core-owned service module; keep package boundary open)
- `app.fluid.keyboard`
- `app.fluid.capture`
- `app.fluid.connect`
- `app.fluid.files`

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
- Build a baseline ARM64 package; optional native backends must have CPU fallback.
- Test the declared minimum API and current target API.
- Record OEM-specific behavior and unsupported integrations.
- Keep app IDs, signing and role eligibility in an architecture decision record before public distribution.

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

- [ ] Each system's actual Android integration contract is documented and implemented before role request.
- [ ] App clients tolerate Core/service absence.
- [ ] Caller identity and permissions are checked at IPC boundary.
- [ ] AI inference is not initialized on app startup paths.
- [ ] A real-device/OEM compatibility matrix is maintained.
- [ ] System role setup and fallback states are tested.
