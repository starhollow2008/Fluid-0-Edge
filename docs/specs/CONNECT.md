# Fluid Connect — System Specification

## 1. Product intent

Fluid Connect unifies contacts, phone/dialer, call history and SMS/MMS around people and conversations. It is one installable application with distinct navigational sections, not one undifferentiated timeline.

## 2. Sections and domain ownership

- **People:** contacts, linked identities, phone numbers, email addresses and contact actions.
- **Calls:** dial pad, call history, favorites and in-call experience.
- **Messages:** SMS/MMS conversations, drafts, attachments and notification actions.
- **Activity:** optional combined chronological view of communication events.

Android's Contacts Provider, Telecom and telephony providers remain authoritative. Fluid may maintain indexes or caches only as required and must keep them consistent with permission and account changes.

## 3. Contacts

- Search and browse contacts.
- View linked numbers and email addresses.
- Create/edit contacts using supported provider intents/APIs.
- Link duplicate identities only with user control.
- Open call or messaging action from a person.
- Respect work profiles, account boundaries and contact access permissions.

## 4. Phone and dialer

A replacement default dialer requires the applicable Android role and a complete Telecom implementation, including an `InCallService` and incoming/ongoing call UI. A dial pad alone is not sufficient.

Requirements:
- dial pad and number lookup;
- incoming, outgoing and ongoing call UI;
- answer, reject, hang up, mute, hold and supported routing controls;
- call history and missed-call state;
- Bluetooth and audio route behavior;
- multi-SIM handling;
- emergency calling behavior must be left to supported Android/Telecom flows;
- interruption, process death and OEM behavior testing.

## 5. Messages

MVP messaging targets SMS/MMS and the Android default SMS role. Implement the required receivers, providers, intent filters and delivery/read flows for the target API. RCS is a separate integration and must not be implied by SMS support.

Requirements:
- conversation list and thread view;
- compose and draft handling;
- supported SMS/MMS attachments;
- delivery and failure states where available;
- search, archive/delete controls and spam filtering;
- notification reply/actions where platform contracts permit.

## 6. Unified activity

The optional activity view may combine call and message events by contact. It must identify the source and timestamp clearly, support filtering and never imply that an SMS and a call are the same kind of event. It should not copy full message content into Fluid Core.

## 7. AI integration

Possible user-invoked or opt-in functions:
- summarize a selected conversation;
- extract date/time/address from selected messages;
- suggest a draft response;
- transcribe a voice note where the audio is available to the app;
- semantic search over authorized local content.

Drafting and sending are separate actions. AI never sends, calls or shares without a clear user action. Message content is excluded from long-term memory by default.

## 8. Privacy and reliability

- Request contacts/call/SMS permissions only when corresponding feature is used.
- Respect work-profile and account boundaries.
- Do not mirror communication content to cloud services by default.
- Do not log phone numbers, message contents or contact identifiers.
- Keep emergency and carrier operations on Android-supported APIs.
- Provide graceful read-only or unavailable states when the app is not the default handler.

## 9. MVP acceptance criteria

- [ ] Contact browsing/search works with granted permission.
- [ ] Default dialer eligibility and InCallService flow are validated on hardware.
- [ ] Incoming and ongoing call UI survives rotation and process pressure according to platform lifecycle.
- [ ] Default SMS eligibility and SMS/MMS flows are validated on supported devices.
- [ ] Dual-SIM behavior is tested where available.
- [ ] Drafting is separated from sending; sends require explicit action.
- [ ] Activity timeline labels event type and source correctly.
