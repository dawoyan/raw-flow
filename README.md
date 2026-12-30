# RawFlow Mobile

Android 12+ photo import, local enhancement, and export for Sony camera and phone images. Application ID: `com.davoyans.rawflow`. Version 0.5.10 is a development preview pending device verification.

## Features

- Import JPEG, HEIF and PNG photos with Photo Picker, the document browser, or the Android share sheet. Smart Cam can also send a saved Clean Portrait for automatic import. A source photo changes only when you choose to replace it.
- SHA-256 deduplication, streamed private copies, a persisted pending-import journal, and a Room processing queue with an in-place migration from the original preview.
- Responsive thumbnail grid, lazy memory-bounded preview decoding, EXIF orientation handling, filename search, status filters, sorting, enlarged original/output comparison, share/open, and retry. Grid or list view.
- Select several photos with Select or a long press, or whole groups with one tap: all, not processed, processed, liked, disliked. Selected photos can be processed with one look, saved to a folder, shared or deleted together.
- Deleting asks whether photos leave only RawFlow or the whole phone. The second choice moves the originals and all edited copies to the phone's trash after Android's own confirmation; it never deletes them permanently.
- Optional local preference learning from 👍/👎 answers adjusts future correction strength for photos with similar brightness and the same style. It only reduces strength, can be reset, and does not retrain Gemma.
- Manual editor with a live preview: 30 sliders for light, color, detail, face, animal and background, a draggable before/after divider, hold to see the original, pinch zoom, undo, and an overlay showing the areas the detector found.
- Centered crop and straighten are saved with edits and applied to preview and export.
- In Face, draw around a false detection with Not a face; the exclusion is saved with that photo and can be restored. For automatic results, specific feedback can moderate future corrections for the same style and brightness; it does not retrain detection.
- Copy debug info (Settings, photo details, Face and Animal tabs): app version, phone, settings, actions, every detection step with its result and time, and all errors. It stays on the phone until copied and holds no picture content or location.
- Looks (AI Auto, Portrait + Nature, Portrait, Nature, Animals, Bright, Vivid, Natural, Black and white) set those same sliders from what was measured in the photo, so every automatic change is visible and can be adjusted. The exported photo lists what was found and changed.
- Cats, dogs, birds, horses and other animals are recognized on the phone. Their fur gets clearer instead of smoothed, dark fur opens up while black stays black, colors get richer and eyes get clearer; people next to them keep their own treatment. The animal face is found by the same hand-written search as in Smart Cam; when it finds no face, only the body is improved.
- Faces, eyes, lips, skin and the person's outline are found on the phone with bundled Google ML Kit models. The face gets light, smooth skin and clear eyes (light and clarity only, never another eye color) while the background separately gets vibrance, clarity and sharpness. Photos are not uploaded; the ML Kit library itself may send anonymous usage and performance statistics to Google.
- Output currently defaults to a maximum edge of 4096 pixels, with an additional heap-dependent pixel budget to avoid excessive allocation. Processing never upscales. Actual output dimensions appear in the photo details.
- Saving an edit asks whether to replace the original or save a copy named like the original with `_RF`. Copies go next to the original when RawFlow may see it, otherwise to Pictures/RawFlow. Both keep the original file time and all metadata: the Exif block including maker notes and location, XMP, IPTC and comments are carried over as they are; only rotation, pixel size and the embedded thumbnail are updated. XMP that points to motion video or HDR data is dropped because that data is not in the edited file. Location can be left out in Settings. HEIF originals are never replaced, because the result is a JPEG.
- A persistent WorkManager queue, foreground progress notifications when permitted by Android, global pause/resume, per-photo cancel/retry, progress persistence, and MediaStore pending-row recovery. A paused photo restarts from its intact private original.
- English, Russian and Armenian interface resources; system light/dark mode; original mirrorless-camera adaptive launcher icon, including a monochrome version on Android 13+.
- Internet access is used only for the optional model download; photo processing and model inference run locally.

## Photo stack (experimental)

Select Photo stack in the library, select two to five JPEGs of the same scene, and choose the main photo. Optionally draw a box around the subject to retain that region from the main photo, then choose strength and start the background merge. The stack stores its selected images and settings, uses the main photo as reference, aligns small translations, skips disagreeing pixels, and saves a separate full-resolution JPEG. Open the finished stack to compare it with the main photo; Undo and Redo change its library state without removing the source photos or exported result. A zero-strength stack preserves the original JPEG image data.

This first version accepts equal-sized sRGB JPEGs only, requires enough memory for one full-size output, and does not handle large rotation, perspective or parallax. JPEG encoding can change pixels even inside the protected region. The reference image and other originals are never modified. Synthetic comparisons are in [Results/tools/index.html](Results/tools/index.html); image quality and operation on actual handheld or bracketed camera photos remain unverified.

## Optional Gemma vision recommendations (experimental)

The standard photo pipeline does not need a model. To use optional on-device recommendations, select the existing `Documents/Shared/gemma-4-e2b.litertlm` in Settings. RawFlow retains read access through Android's document picker; it does not copy or delete the shared model. If the model is absent, the Settings download button saves it to the same shared location over Wi-Fi and verifies its pinned SHA-256. The expected file is 2,588,147,712 bytes. Disconnecting it in RawFlow does not affect other apps.

The model receives a downscaled image and suggests a style for your review. The app tries GPU and then CPU, and Settings can copy diagnostic logs containing startup stages and errors. The app uses LiteRT-LM 0.20.0 on-device. Model access and inference still require testing on a compatible ARM64 device with sufficient memory. No model is bundled and the ordinary photo pipeline works without one.

## Build and test

JDK 17, Android SDK platform 35. The Gradle wrapper uses 9.3.1.

```sh
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
```

CI builds the debug APK, compiles the instrumentation tests and runs JVM tests. Device tests require a connected device/emulator. See [TESTING.md](TESTING.md) for the actual verification checklist.

CI also runs Android lint. Import reads capture time from public EXIF date, subsecond and time-zone attributes; a missing time-zone offset is interpreted as UTC, as in the previous importer.

The release APK remains signed by the machine's debug key, as in the existing preview, and is not a production-signed release. Use a persistent private signing key for stable upgrades and production distribution.

## Remaining limitations

- ARW and other RAW originals are detected and skipped; true sensor RAW development requires a separate supported RAW decoder. The app accepts the JPEG/HEIF camera exports, including full-size imports from Sony Imaging Edge Mobile.
- JPEG/HEIF support depends on platform decoders; the HEIF path, camera EXIF orientation and high-resolution behavior need testing using real Sony files. No representative Sony fixture was available.
- Android share providers sometimes grant only transient file access. The journal resumes available URI grants after reopening, and complete staged private copies can be recovered. If a source grant expires before copying finishes, the import is reported as failed and that source must be selected again.
- Privacy is designed into pixel re-encoding; metadata and crash-window behavior need validation on device. This preview is not yet a production backup or sensitive-photo workflow.
- Stage A is incomplete: full-resolution tiled processing, automatic white balance, scene safeguards, the requested complete analysis, exact collision-safe output naming, all interruption and share tests, and physical-device performance measurements are not implemented or verified. The existing output is downscaled.
- Notification actions and the Android 15 service type need device testing, including foreground start restrictions and timeout recovery.
- The optional Gemma screen is an experimental earlier feature, not the requested automatic naming and tagging pipeline in stage B.

