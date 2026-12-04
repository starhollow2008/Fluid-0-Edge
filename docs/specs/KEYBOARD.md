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

The current native surface has a dedicated 1–0 row, QWERTY letter rows, shift/delete, cursor-back and cursor-forward controls, a Space key, a multicontext key and an editor-action key. The lower letter row gives Shift, all seven letters and Backspace equal-width key shells. Each visible keycap is inset inside a larger per-key touch target; pressed-state feedback is driven from the key's pressed state. The bottom row is ordered ?123/ABC, multicontext, cursor-left, Space, cursor-right and editor action. All five non-space keys have equal width; Space takes a wider 2.8-unit share and has no text label. Tapping ?123 opens the number/symbol layout. The cursor-left and cursor-right keys remain tap-to-move controls and show comma/period markers above them; long-pressing cursor-left inserts comma and long-pressing cursor-right inserts period. The selection control is in the upper toolbar immediately before Clipboard; its single tap selects the current word, double-tap selects from the start through the current word, and long-press selects all text. Its overlapping-sheets SVG/vector icon has no button background. The multicontext key uses a circular SVG/vector shell split into three triangular sections for the smiley, settings gear and language globe. A normal tap opens the emoji panel directly; holding the key opens a horizontal three-option SVG picker for Emojis, Settings and Language, with sliding selection and release-to-activate behavior. The upper toolbar places privacy and dictation controls on the left, keeps suggestions in the middle, and places selection/copy immediately before the rightmost clipboard control. The candidate strip provides deterministic offline English/Spanish prefix completions, explicit tap-to-apply spelling corrections and phrase candidates based only on the last word committed during the current keyboard session. The numbers/symbols layout switches to a Gboard-style symbol page and returns to letters with ABC while preserving context, delete and editor action; the context key stays immediately before Space in both layouts. The clipboard control opens an inline panel with recent clipboard content and pinned snippet cards, plus Pin and Edit actions; it reads clipboard contents only after the user opens the panel. The multicontext key opens an inline searchable emoji grid populated from the complete Unicode Emoji 18.0 fully-qualified sequence dataset, with bundled Noto Color Emoji 18.0 glyph rendering so unsupported system-font glyphs do not appear as tofu boxes, plus SVG category icons and labels. Emoji Recents are optional, disabled by default, stored locally only after opt-in and cleared when disabled. Toolbar, key, picker and panel colors come from paired light/dark resource palettes so text, vector icons and pressed states keep readable contrast on both surfaces. Word selection reads only bounded text around the cursor after an explicit gesture, calculates offsets immediately, and does not retain or log editor text; it is disabled in sensitive/password editors. Space first finishes the active composing region and then commits a separator so the typed word is not replaced. Backspace deletes an active selection through the editor and supports repeat while held.

Clipboard history is opt-in and disabled by default. When enabled, the IME registers a clipboard-change listener only while its keyboard view is visible and the focused editor is not sensitive; it stores at most 20 plain-text entries (8,192 characters each) in app-private preferences. It does not collect clipboard content while another app is active, and it never collects in password or sensitive editors. Disabling history immediately unregisters collection and clears saved history. Users can also clear history from Personalization & privacy settings. With history disabled, the clipboard is read only after the user opens its panel or explicitly chooses Pin. Pinned snippets remain separate, are created only after an explicit pin action, are bounded to 8,192 characters, and are stored in app-private preferences. The IME uses no Core or AI dependency for baseline typing, does not read surrounding editor text, persist ordinary typed text, log keystrokes or learn vocabulary without the dictionary gate.

Password, visible-password, web-password and numeric-password input types are detected from `EditorInfo.inputType`. The `IME_FLAG_NO_PERSONALIZED_LEARNING` flag is also honored. The toolbar shows a compact privacy indicator; clipboard access is hidden and microphone/suggestion actions are suppressed in sensitive fields. This is a privacy gate in the shell, not yet a complete personalization/AI subsystem.

The current implementation is still an early keyboard slice. It includes an initial deterministic offline suggestion engine and dictionary-gated, opt-in personal word learning. It does not claim physical-device default-IME certification, complete prediction/correction, streaming dictation or AI writing tools; those remain separate implementation deliverables and release gates.

### 2.2 Settings and app entry

`KeyboardSettingsActivity` is the Keyboard-owned settings home. The Keyboard app entry, the keyboard's Settings context action and Fluid Core's Applications section navigate to this destination. Fluid Core uses an explicit, package-scoped activity intent guarded by a first-party signature permission; it does not read or mirror Keyboard preferences, learned words, clipboard history or pinned snippets. The two apps remain separate packages and processes. The settings home groups Android IME setup and picker actions, language/layout handoff, personalization/privacy, clipboard history and pinned snippets. Appearance is informational until a user-facing appearance preference exists; do not imply a theme control is available when it is not. Existing privacy and pinned-snippet activities remain Keyboard-owned destinations so their persisted data and internal navigation are unchanged. The launcher entry is a dedicated `KeyboardLauncher` activity alias targeting the internal `KeyboardActivity`, visible by default. The settings switch may disable or restore only that alias component; it must never disable the target activity or `InputMethodService`, or remove the IME from Android's input-method list. When the launcher entry is hidden, the Core dashboard remains an alternate user-visible route back to Keyboard settings.

## 3. Typing behavior

- Render key feedback immediately on touch-down.
- Support long-press alternate symbols with horizontal slide-to-select option pickers, and configurable key repeat where appropriate.
- Keep cursor-back and cursor-forward as primary tap actions; long-press cursor-left to insert comma and long-press cursor-right to insert period. A normal ?123 tap opens the number/symbol layout. Place the selection key immediately before Clipboard in the upper toolbar, with single-tap word selection, double-tap select-through-current-word, and long-press select-all.
- Provide a dedicated number row, cursor movement, selection, explicit clipboard paste, undo/redo where supported, and editor action labels.
- Keep clipboard history disabled by default; only collect while the keyboard is visible after explicit opt-in, with immediate stop-and-clear behavior when disabled. Pinned snippets remain explicit user-managed items.
- Keep emoji recents disabled by default; save at most 30 selected emoji locally only after explicit opt-in, and clear them when disabled.
- Reserve the toolbar's candidate strip for local suggestions and expose dictation through an explicit microphone control.
- Learn a word only when the user explicitly commits a separator or selects a next-word candidate. Finishing composition because focus changes, the keyboard closes or the cursor moves must not teach the partial token.
- Keep one-off words pending; expose a learned word to suggestions and the personal-lexicon UI only after the same word is committed again. This reduces accidental key-mashes and typos without imposing an English-only spelling filter.
- Respect editor-provided input type, capitalization, autocorrect and completion hints. Derive automatic Shift state from the active editor cursor caps mode; sentence capitalization must not capitalize every word after ordinary spaces, and editors without capitalization flags must not be forced to uppercase.
- Avoid layout shifts while the user is typing.
- Make predictions dismissible and reversible; never silently replace text in a way that loses the original.

## 4. Prediction and correction

Prediction is a separate, small, fast subsystem—not a general LLM on every keystroke. Use local frequency/sequence models, compact neural models or hybrid ranking. The prediction API should return candidates with confidence, language and replacement range.

The initial baseline is deterministic and offline: a compact English/Spanish vocabulary provides prefix completions and tap-to-apply edit-distance corrections; a small local phrase table provides next-word candidates. When the user has enabled personalization, bounded learned-word frequencies may rank candidates. The suggestion worker is cancellable, stale results are dropped, and a dismiss control hides candidates for the current input context. Completion and correction candidates replace only the IME's tracked composing token after an explicit tap. A next-word candidate is committed with a trailing space after an explicit tap. There is no silent autocorrection. The engine consumes only the current composing token, the last complete word explicitly committed in this IME session, the selected/editor-hinted language and the opt-in word-only lexicon. It never reads surrounding editor text or clipboard content. All prediction is suppressed in sensitive/password fields.

Correction must distinguish spelling mistakes from:
- slang and profanity;
- names and proper nouns;
- usernames and technical terminology;
- code, URLs, addresses and identifiers;
- words deliberately added to the personal dictionary.

Personalization is opt-in and disabled by default. Only an explicit separator commit or an explicitly selected next-word candidate submits the completed token to Android's active spell-checker dictionary; finishing composition because focus changes, the keyboard closes or the cursor moves must not teach the partial token. A compatible spell-checker must confirm that the token is already in its dictionary, otherwise it is not learned. The lexicon stores bounded, normalized individual words with frequency metadata only; one-off entries remain pending and are not exposed as learned vocabulary until the same word is explicitly committed again. It never stores complete messages or surrounding editor text. Users can inspect learned vocabulary, delete individual items, clear all learning and disable future learning. Password and sensitive editors are excluded regardless of the user preference. Names, slang and specialist vocabulary should be added to Android's personal dictionary to qualify for learning. The Keyboard app exposes these controls in its privacy settings screen.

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
- Clipboard history is disabled by default and requires explicit opt-in. When enabled, observe clipboard changes only while the IME is visible and outside sensitive editors; never poll in the background or collect while another app is active. Disabling history stops collection and clears its stored items.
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
