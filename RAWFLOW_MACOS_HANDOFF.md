# RawFlow Android changes — macOS handoff

**Prepared:** 30 December 2026  
**Scope:** Recent Android work in `raw-flow`, including changes still uncommitted in the working tree. Camera connection and import are excluded. This is a handoff for comparing implementations, not a claim that macOS lacks these features. Some features were already inspired by the macOS app; compare before implementing.

## Portraits and the whole person

- Person segmentation runs on the full analysis image instead of a crop inferred from face size. The resulting person mask is retained for subject-area adjustments. The current detection path still requires a detected or manually supplied face before accepting a person mask; it is not general person detection when no face is found.
- Face-specific skin smoothing, skin tone, face light and face haze masks are restricted to the face oval. The previous skin mask could extend onto skin-colored neck and shoulder pixels.
- The background/nature mask protects detected faces and animals, while the rest of a person's body is treated as background for these adjustments. This also affects background blur, so check that behavior against the desired macOS result.
- Newly generated automatic looks no longer add face light, face haze, skin smoothing, skin tone or eye enhancement automatically. The controls remain available manually; existing saved edits are not cleared.
- Users can mark a missed face or reject a false face detection; exclusions are saved with the photo and can be restored. Manual eye areas are supported as well.

**Android references:** `app/src/main/java/com/davoyans/rawflow/SceneDetector.kt`, `PhotoEngine.kt`, `Edits.kt`, `Editor.kt`.

**Validation:** Synthetic unit tests cover body/background and face-mask separation. Full-body segmentation, boundaries and visual quality still need real-photo testing; segmentation can fail and fall back to a face-based shape.

## Reference face detail — experimental

- From the photo viewer, the user can choose a reference image, pick a detected face in the target and reference, preview the result, compare it and save a new PNG without overwriting either input.
- Uses Android's built-in face detector and transfers a small amount of aligned luminance detail. The user chooses the matching person; there is no identity matching.
- The output is limited to 4096 pixels on the longest side and 12 megapixels. The observed improvement was subtle; this is not proven deblurring or face reconstruction.
- Emulator tests covered selecting faces, preview, comparison and saving with supplied test photos. The system file picker and results across poses, lighting and real photos still need verification.

**Android references:** `ReferenceFaceActivity.kt`, `FaceReferenceDetail.kt`, `app/src/androidTest/java/com/davoyans/rawflow/ReferenceFaceScreenTest.kt`.

## Local areas and masks

- The editor can show detected face, eye, teeth, animal and generic areas, plus manually drawn rectangular areas. Users can select, move, resize, change type or remove areas, and undo changes. Detected-area suppression is saved with the edits.
- Manual area types include face, eyes, teeth, animal, nature, sky, object and subject. Local adjustments include exposure, contrast, highlights, shadows, warmth, tint, saturation, clarity, texture and dehaze, with density. Face, eye and teeth areas connect to their corresponding face tools.
- The subject option uses the person mask and has a size adjustment. Rectangular adjustment masks feather at their edges; locations are stored as fractions of the uncropped image.
- Area type suggestions are available for a drawn region. Treat suggestions as advisory: actual detection quality and touch workflows still need real-device and real-photo testing.
- The colored AI overlay leaves undetected pixels transparent rather than painting the entire frame as background.
- A teeth control and detected teeth regions exist; teeth detection and whitening quality still need testing on real smiles and occlusions.

**Android references:** `Editor.kt`, `AreaOverlay.kt`, `AreaSuggestion.kt`, `TeethAreas.kt`, `Edits.kt`, `PhotoEngine.kt`.

## Crop, gradient and history

- Independent left, top, right and bottom crop-edge sliders allow asymmetric crops alongside the existing centered crop and straighten controls. Values persist and are used by preview, export and coordinate mapping. The Android version does not provide draggable crop-frame handles or aspect-ratio presets as part of this change.
- A local gradient can be drawn and saved with exposure, contrast, saturation and clarity. The current Android model stores **one** gradient, with normalized endpoints; it is not the macOS multiple-gradient design described in `TODO.md`.
- Redo was added to editor history alongside undo.
- Existing saved edit data remains readable; new crop edges, gradient, local areas and suppression are serialized with the edits. Android and macOS use different storage formats, so match behavior rather than assuming binary compatibility.

**Android references:** `CropGeometry.kt`, `Editor.kt`, `Edits.kt`, `PhotoEngine.kt`; tests in `CropGeometryTest.kt` and `PhotoEngineTest.kt`.

## Photo feedback and learning

- Added specific feedback for excessive brightness, colors and overall look. Counts are grouped by style and image brightness and moderate future automatic corrections; they do not change manual edits or retrain face detection or a generative model.
- A reset clears the local learning preferences. Feedback is restricted to eligible automatic results; it should not be interpreted as a general model-training system.

**Android references:** `LocalLearning.kt`, `MainActivity.kt`, `SpecificFeedbackTest.kt`.

## Library and other Android work

- Removed the search field and its filename filtering from the first library page. Selection groups now operate across the photo collection rather than a search result. Apply this on macOS only if the same product choice is wanted there.
- Clean Portrait PNG imports from Smart Cam are preserved as finished, lossless imports instead of entering the ordinary enhancement queue. The Android app imports the completed portrait; it does not implement the Mac Clean Portrait removal engine itself.
- Batch selection, list view, batch processing, export/share/delete, EXIF capture-date handling and related work are present in the Android branch. Check macOS before porting; these are not necessarily new there.

**Android references:** `MainActivity.kt`, `PhotoImporter.kt`, `ExifCaptureTime.kt`, `README.md`.

## Work started but not complete

- RGB white-balance gains are saved and applied in linear light. A separate guarded gray-point calculation exists, but the user-facing picker, auto white balance and real-photo calibration are not complete.
- A standalone grayscale Sobel energy/gradient-direction measurement has synthetic tests, but is not connected to photo-quality decisions. Sharpness classification, noise compensation and device performance have not been validated.
- Local-area interaction, teeth detection, automatic suggestions, the reference-face effect and body segmentation all need broader real-photo testing. Do not treat these prototypes as fully validated production features.

**Android references:** `GrayPoint.kt`, `QualityGradient.kt`, `Edits.kt`, `PhotoEngine.kt`, `CHANGELOG_CODEX.md`, `TODO.md`.

## Suggested macOS comparison order

1. Check the portrait masks and automatic face adjustments, especially full body versus face-only processing.
2. Compare crop edge controls, area editing and gradient behavior with the existing macOS implementation.
3. Evaluate reference-face detail and teeth detection on representative photos before adopting them.
4. Review specific feedback and whether the library search change fits the macOS workflow.

For detailed implementation and prior testing notes, see `CHANGELOG_CODEX.md`; for the earlier Android/macOS feature comparison, see `TODO.md`. Both reflect work in progress and may contain older assumptions.
