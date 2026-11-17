# Fluid Capture — System Specification

## 1. Product intent

Fluid Capture consolidates camera, photo/video library, QR/barcode scanning, document scanning and basic media editing into one media-oriented application. A QR scanner should not require a separate app when the camera already has the necessary image stream.

## 2. Internal modules

- **Camera:** photo/video capture, preview, lens selection, zoom, flash and supported hardware controls.
- **Scanner:** QR and barcode decoding, document edge detection, perspective correction and capture workflow.
- **Library:** MediaStore indexing, albums, metadata, thumbnails and recent media.
- **Editor:** crop, rotate, annotate and basic image adjustments.
- **Viewer:** photo, video and generated document preview.
- **Search:** deterministic metadata filters, with optional local semantic image retrieval.
- **Export/share:** content URI generation, PDF export and Android Sharesheet integration.

These modules share app UI and data contracts but remain separable internally. Camera capture must not depend on the gallery process being alive.

## 3. Camera

Use CameraX for the baseline camera pipeline and Camera2 interop for advanced controls where supported. Discover device capabilities at runtime; do not promise manual exposure, RAW, HDR or frame-rate options on hardware that does not expose them.

Requirements:
- photo and video capture;
- front/rear lens selection;
- zoom and flash controls;
- resolution/aspect-ratio options based on capabilities;
- clear capture progress and failure state;
- orientation and metadata handling;
- graceful behavior when a camera is unavailable or busy.

### 3.1 Initial CameraX preview slice

The first Capture application package is `app.fluid.capture`. It uses CameraX 1.6.2 for a lifecycle-bound `Preview` use case and Camera2 metadata for runtime camera characteristics. It discovers camera IDs and lens facing, JPEG output sizes, flash availability, video-stabilization modes and focal lengths; options are shown only when the device reports them. Rear-facing is the default when present, otherwise the first reported camera is used.

Camera permission is requested only from the Capture screen. A denied or revoked permission leaves a visible fallback with an explicit grant action. CameraX `CameraState` reports opening, open, pending, closing and camera errors; the UI does not label preview as ready until CameraX reports an open camera. The use case is bound to the Activity lifecycle and explicitly unbound when the preview surface is removed, so it stops in the background and reacquires on resume. Missing, busy, interrupted or unsupported cameras produce a safe unavailable/error state.

This slice implements the preview and capability-discovery boundary only. It does not yet implement photo/video saving, manual controls, recording, scanner analysis, gallery, or editor flows. Emulator verification covers screen and permission fallback; camera image quality, hardware capability reporting and long-run thermal behavior still require physical-device validation.

## 4. Scanner

Supported deterministic formats should include common QR and barcode symbologies. Decode locally from camera frames. Recognized payloads are shown before opening or executing their contents.

Document scanning:
1. Detect page boundaries.
2. Let the user correct the detected corners.
3. Apply perspective correction.
4. Support multi-page capture.
5. Export PDF or image.
6. Run OCR locally where a compatible model/engine is installed.

Do not send QR URLs, document text or images to a model automatically. AI may optionally interpret a decoded payload or extracted document content after user action.

## 5. Library

Use MediaStore and scoped media access. Support date, album, media type, favorites, recently deleted where feasible, metadata/EXIF inspection and thumbnail caching. Honor Photo Picker and partial media access behavior.

Avoid duplicating source media into a second private library unless the user explicitly imports it. Generated scans should be stored in a clear user-selected or configured location.

## 6. Media editing and viewing

MVP editing includes crop, rotate, simple adjustments and annotation. Use non-destructive edit metadata or create an exported copy; never overwrite originals without an explicit confirmation and recoverable path.

## 7. AI integration

Candidate tasks:
- OCR and document field extraction;
- local semantic image search;
- scene/object descriptions;
- document classification;
- optional text summaries.

Use deterministic decoders and OCR before LLM interpretation. Model availability must not affect basic camera, gallery or QR functionality.

## 8. Performance and privacy

- Keep camera preview on a real-time pipeline and avoid AI work on the camera UI thread.
- Bound frame sampling for vision tasks.
- Stop camera and microphone resources on lifecycle exit.
- Do not index private media outside granted access.
- Make semantic indexing opt-in and deletable.
- Avoid uploading image content or EXIF by default.

## 9. MVP acceptance criteria

- [ ] Photo/video capture works on a physical Android device.
- [ ] Camera capability options are discovered dynamically.
- [ ] QR and selected barcode formats decode locally.
- [ ] QR actions display payload/target and require an explicit user action.
- [ ] Document corner correction and PDF export work.
- [ ] Library respects scoped/partial media permissions.
- [ ] Original media is not silently overwritten.
- [ ] Camera remains usable with Fluid AI absent.
