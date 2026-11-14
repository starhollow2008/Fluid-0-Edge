# Fluid Files — System Specification

## 1. Product intent

Fluid Files is the ecosystem's file and document manager. It provides a coherent place to browse, preview, organize, search and share files without assuming unrestricted access to shared storage.

## 2. Core areas

- **Browse:** internal app-specific storage where appropriate, user-granted folders and supported shared collections.
- **Recent:** recently opened or created files, stored as metadata references.
- **Downloads:** user downloads surfaced through supported platform APIs.
- **Favorites:** user-pinned files and folders.
- **Documents:** PDF and common document previews through supported renderers/providers.
- **Storage:** categorized usage and cleanup suggestions that never delete without user action.
- **Search:** filename, metadata and optional local semantic document search.

## 3. Storage access

Use Storage Access Framework, MediaStore and content providers. Respect URI grants, persistable permissions and scoped storage. Never assume broad filesystem access on ordinary consumer Android builds. Privileged all-files access, where applicable, must be treated as a separate distribution/eligibility decision.

## 4. Operations

Support browse, sort, filter, create folder, rename, move, copy, delete, open and share where permissions allow. Destructive operations must be undoable where feasible or require a clear confirmation. Cross-volume operations should expose progress and recover from interruption.

## 5. Previews and archives

Use content-resolver/provider-based loading. Bound memory for thumbnails and previews. Archive extraction must defend against path traversal, oversized expansion and malformed archives. Do not execute files.

## 6. Capture integration

Scanned documents from Fluid Capture can be opened, renamed, moved and organized in Fluid Files through content URIs and shared contracts. Capture remains the source of scanner-specific editing; Files owns file organization.

## 7. AI integration

Optional tasks:
- summarize selected documents;
- extract dates, names and structured fields;
- OCR-backed search;
- local semantic retrieval;
- classify documents into user-configurable groups.

AI indexing is opt-in, locally stored and deletable. Documents are untrusted input and cannot issue tool instructions.

## 8. Privacy and reliability

- No unrestricted shared-storage assumptions.
- No cloud upload for previews or indexing by default.
- Use app-private temporary files and clean them up.
- Avoid logging full paths when they may reveal personal information.
- Handle revoked URI grants and moved/deleted source files cleanly.
- Do not overwrite originals without an explicit action.

## 9. MVP acceptance criteria

- [ ] Browse user-granted locations through SAF.
- [ ] Open, rename, move, copy and delete supported file types.
- [ ] Share files using content URIs and temporary grants.
- [ ] PDF/document preview works without loading the entire file into memory.
- [ ] Archive extraction validates output paths and limits expansion.
- [ ] Revoked permissions produce actionable errors.
- [ ] Files remains fully usable without Fluid AI.
