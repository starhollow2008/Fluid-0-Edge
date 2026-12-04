# Fluid Keyboard — System Specification

## 1. Product intent

Fluid Keyboard is a native Android IME focused on low-latency typing, high-quality local prediction, multilingual input and accurate dictation. It must not depend on Fluid AI being active for normal text entry.

A major product requirement is faithful transcription: the speech pipeline must not censor profanity, slang or informal language.

## 2. Architecture

- **IME shell:** Android `InputMethodService`, input connection, editor actions, lifecycle and keyboard window.
- **Layout engine:** QWERTY and supported alternate layouts, symbols, number row, multilingual switching and one-handed/floating modes.
- **Prediction engine:** lightweight local next-word and phrase prediction.
- **Correction engine:** spelling/grammar suggestions with preservation of intentional slang and user vocabulary.
- **Personal lexicon:** locally stored user words, frequency signals, language settings and explicit forget/clear controls.
- **Dictation pipeline:** microphone permission and user-triggered capture, VAD, streaming ASR, optional punctuation restoration.
- **AI bridge:** explicit contextual rewrite/translate/summarize actions routed through Fluid AI.
- **Privacy gate:** suppress learning and contextual extraction in password and sensitive fields.

### 2.1 Initial native IME shell

The first installable keyboard package is `app.fluid.keyboard`. Its manifest declares an exported `InputMethodService` protected by `android.permission.BIND_INPUT_METHOD` and a standard `android.view.im` metadata resource with English (US) and Spanish subtypes. A normal app activity links to Android's keyboard settings and picker and provides local test editors.

The current native surface has a dedicated 1–0 row, QWERTY letter rows, shift/delete, cursor-back and cursor-forward controls, a Space key and an editor-action key. Space first finishes the active composing region and then commits a separator so the typed word is not replaced. The cursor-back key remains the primary tap action; its long-press menu exposes emoji, language switching and keyboard settings. The cursor-forward key remains the primary tap action; its long-press menu exposes comma and period. The top toolbar provides an explicit clipboard action, a microphone affordance, an input-language control, a privacy indicator and a candidate strip. The candidate strip uses a deterministic offline English/Spanish baseline for prefix completions, explicit tap-to-apply spelling suggestions and phrase candidates based only on the last word entered during the current keyboard session.

The clipboard is read only after the user opens its toolbar menu and explicitly chooses Paste or Pin. The same menu lists pinned snippets for direct insertion into the focused editor and opens a separate management screen for add, rename and delete. A snippet is written only after an explicit pin action, is bounded to 8,192 characters, and is stored in app-private preferences. The keyboard never monitors clipboard changes, polls the clipboard in the background or builds automatic history. The IME uses no Core or AI dependency for baseline typing, does not read surrounding editor text, persist ordinary typed text, log keystrokes or collect vocabulary.

Password, visible-password, web-password and numeric-password input types are detected from `EditorInfo.inputType`. The `IME_FLAG_NO_PERSONALIZED_LEARNING` flag is also honored. The toolbar shows a compact privacy indicator; clipboard access is hidden and microphone/suggestion actions are suppressed in sensitive fields. This is a privacy gate in the shell, not yet a complete personalization/AI subsystem.

The current implementation is still an early keyboard slice. It does not claim physical-device default-IME certification, complete language coverage, streaming dictation or AI writing tools. Those remain separate implementation deliverables and release gates.

## 3. Typing behavior

- Render key feedback immediately on touch-down.
- Support long-press alternate symbols and configurable key repeat where appropriate.
- Keep cursor-back and cursor-forward as the primary tap actions; offer emoji/language/settings on cursor-back long-press and comma/period on cursor-forward long-press.
- Provide a dedicated number row, cursor movement, selection, explicit clipboard paste, undo/redo where supported, and editor action labels.
- Keep clipboard access user-triggered only; pinned snippets are explicit user-managed items, not a background clipboard history.
- Reserve the toolbar's candidate strip for local suggestions and expose dictation through an explicit microphone control.
- Learn a word only when the user explicitly commits a separator or selects a next-word candidate. Finishing composition because focus changes, the keyboard closes or the cursor moves must not teach the partial token.
- Keep one-off words pending; expose a learned word to suggestions and the personal-lexicon UI only after the same word is committed again. This reduces accidental key-mashes and typos without imposing an English-only spelling filter.
- Respect editor-provided input type, capitalization, autocorrect and completion hints.
- Avoid layout shifts while the user is typing.
- Make predictions dismissible and reversible; never silently replace text in a way that loses the original.

## 4. Prediction and correction

Prediction is a separate, small, fast subsystem—not a general LLM on every keystroke. Use local frequency/sequence models, compact neural models or hybrid ranking. The prediction API should return candidates with confidence, language and replacement range.

The initial baseline is deterministic and offline: a compact English/Spanish vocabulary provides prefix completions and tap-to-apply edit-distance corrections; a small local phrase table provides next-word candidates. When the user has enabled personalization, bounded learned-word frequencies may rank candidates. The suggestion worker is cancellable, stale results are dropped, and a dismiss control hides candidates for the current input context. Completion and correction candidates replace only the IME's tracked composing token after an explicit tap. A next-word candidate is committed with a trailing space after an explicit tap. There is no silent autocorrection. The engine consumes only the current composing token, the last complete word the user typed in this IME session, the selected/editor-hinted language and the opt-in word-only lexicon. It never reads surrounding editor text or clipboard content. All prediction is suppressed in sensitive/password fields.

Correction must distinguish spelling mistakes from:
- slang and profanity;
- names and proper nouns;
- usernames and technical terminology;
- code, URLs, addresses and identifiers;
- words deliberately added to the personal dictionary.

Personalization is opt-in and disabled by default. When enabled, the lexicon stores bounded, normalized individual words with frequency metadata only; one-off entries remain pending and are not exposed as learned vocabulary until confirmed by a second explicit commit. It never stores complete messages or surrounding editor text. Users can inspect learned vocabulary, delete individual items, clear all learning and disable future learning. Password and sensitive editors are excluded regardless of the user preference. The Keyboard app exposes these controls in its privacy settings screen.

## 5. Speech-to-text

- User explicitly starts dictation and can stop/cancel at any time.
- Stream partial hypotheses and a final transcript.
- Preserve profanity, slang, dialect and informal speech as recognized.
- Do not run a profanity replacement, asterisk substitution or content-sanitization pass.
- Punctuation/casing restoration must not rewrite lexical content.
- Allow language selection and language auto-detection where supported.
- Support custom vocabulary and names.
- Provide clear microphone state and permission failure feedback.
- Store no audio or transcript beyond the insertion/session lifecycle unless the user explicitly saves it.

ASR quality is measured separately from punctuation restoration. Tests must include profanity, code-switching, Spanish/English, names, noisy environments and punctuation edge cases.

## 6. AI writing tools

The AI toolbar is contextual and user-invoked: rewrite, adjust tone, translate, correct grammar, summarize and expand. It must preview proposed text and allow accept/reject. It must not intercept normal typing or transmit text without a clear action and applicable permission.

## 7. Privacy and security

- Never learn from password fields.
- Disable AI/context features for password and sensitive input types.
- Never log raw typed text.
- Never send typed text to a remote provider for prediction by default.
- Microphone activation is explicit and visibly indicated.
- Clipboard access follows Android restrictions and an explicit user action. Never poll or scrape the clipboard in the background.
- Hide clipboard access in password/sensitive editors; never log clipboard content. Pinned snippets require explicit user action and remain app-private.
- User can clear learned data and dictation history.

## 8. Motion and accessibility

Use the shared Fluid motion tokens. Keys and controls provide immediate press feedback; gesture typing tracks the finger without per-move UI recompositions. Support Dynamic Type/system font scaling, screen readers, contrast preferences, configurable haptics and reduced motion.

## 9. MVP acceptance criteria

- [ ] Can be selected as the default IME.
- [ ] Correctly handles text composition, cursor, selection and editor actions.
- [ ] Password fields suppress learning and AI context.
- [ ] Baseline typing works when Fluid Core/AI are unavailable.
- [ ] Prediction is local, cancellable and measured.
- [ ] Dictation streaming works on supported device profile.
- [ ] Profanity and slang are not censored by the transcription pipeline.
- [ ] User can clear learned vocabulary and disable personalization.
- [ ] No raw typed content appears in logs or analytics.
