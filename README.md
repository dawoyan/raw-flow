# RawFlow Mobile

Android 12+ photo import, local enhancement, and export for Sony camera and phone images. Application ID: `com.davoyans.rawflow`. Version 0.2.1 is a development preview pending device verification.

## Features

- Import JPEG and HEIF photos with Photo Picker, the document browser, or the Android share sheet. The app never modifies a source photo.
- SHA-256 deduplication, streamed private copies, a persisted pending-import journal, and a Room processing queue with an in-place migration from the original preview.
- Responsive thumbnail grid, lazy memory-bounded preview decoding, EXIF orientation handling, filename search, status filters, sorting, enlarged original/output comparison, share/open, retry, and remove-from-library confirmation. Removing an entry retains camera originals and exported photos.
- Local histogram analysis and conservative, deterministic brightness/contrast/color adjustments. Styles: Natural, Vivid, Portrait, Black and white, and Original (no tone adjustments; still a new JPEG).
- Output maximum edge of 2048, 4096 (default), or 6144 pixels, with an additional heap-dependent pixel budget to avoid excessive allocation. Processing never upscales. Actual output dimensions appear in the photo details.
- Export to Pictures/RawFlow as 95-quality JPEG with a capture-time/hash/ID-based unique filename. Re-encoding retains selected camera and capture-time EXIF fields, normalizes orientation, and does not copy GPS, XMP or maker notes. Capture time is also retained for naming and MediaStore date metadata.
- A persistent WorkManager queue, foreground progress notifications when permitted by Android, global pause/resume, per-photo cancel/retry, progress persistence, and MediaStore pending-row recovery. A paused photo restarts from its intact private original.
- English, Russian and Armenian interface resources; system light/dark mode; original mirrorless-camera adaptive launcher icon, including a monochrome version on Android 13+.
- No app internet permission and no cloud processing.

## Optional Gemma vision recommendations (experimental)

The standard photo pipeline does not need a model. To use optional on-device recommendations, select the existing `Documents/Shared/gemma-4-e2b.litertlm` in Settings. RawFlow retains read access through Android's document picker; it does not copy or delete the shared model. The expected file is 2,588,147,712 bytes. Disconnecting it in RawFlow does not affect other apps.

The model receives a downscaled image and suggests a style for your review. The app uses LiteRT-LM 0.19.1 on-device. Model access and inference still require testing on a compatible ARM64 device with sufficient memory. No model is bundled and the ordinary photo pipeline works without one.

## Build and test

JDK 17, Android SDK platform 35. The Gradle wrapper uses 8.11.1.

```sh
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
```

CI builds the debug APK, compiles the instrumentation tests and runs JVM tests. Device tests require a connected device/emulator. See [TESTING.md](TESTING.md) for the actual verification checklist.

The release APK remains signed by the machine's debug key, as in the existing preview, and is not a production-signed release. Use a persistent private signing key for stable upgrades and production distribution.

## Remaining limitations

- ARW and other RAW originals are detected and skipped; true sensor RAW development requires a separate supported RAW decoder. The app accepts the JPEG/HEIF camera exports, including full-size imports from Sony Imaging Edge Mobile.
- JPEG/HEIF support depends on platform decoders; the HEIF path, camera EXIF orientation and high-resolution behavior need testing using real Sony files. No representative Sony fixture was available.
- Android share providers sometimes grant only transient file access. The journal resumes available URI grants after reopening, and complete staged private copies can be recovered. If a source grant expires before copying finishes, the import is reported as failed and that source must be selected again.
- Privacy is designed into pixel re-encoding; metadata and crash-window behavior need validation on device. This preview is not yet a production backup or sensitive-photo workflow.
- The original full product prompt was not present in this repository. This implementation follows the explicitly requested icon/thumbnails and the missing-feature list from the previous README; unrecorded requirements may remain.

