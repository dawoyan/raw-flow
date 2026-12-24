# RawFlow Mobile

Android 12+ photo import, local enhancement, and export for Sony camera and phone images. Application ID: `com.davoyans.rawflow`. Version 0.2.0 is a development preview pending Android build/device verification.

## Features

- Import JPEG and HEIF photos with Photo Picker, the document browser, or the Android share sheet. The app never modifies a source photo.
- SHA-256 deduplication, streamed private copies, a persisted pending-import journal, and a Room processing queue with an in-place migration from the original preview.
- Responsive thumbnail grid, lazy memory-bounded preview decoding, EXIF orientation handling, filename search, status filters, sorting, enlarged original/output comparison, share/open, retry, and remove-from-library confirmation. Removing an entry retains camera originals and exported photos.
- Local histogram analysis and conservative, deterministic brightness/contrast/color adjustments. Styles: Natural, Vivid, Portrait, Black and white, and Original (no tone adjustments; still a new JPEG).
- Output maximum edge of 2048, 4096 (default), or 6144 pixels, with an additional heap-dependent pixel budget to avoid excessive allocation. Processing never upscales. Actual output dimensions appear in the photo details.
- Export to Pictures/RawFlow as 95-quality JPEG with a capture-time/hash/ID-based unique filename. Re-encoding does not copy original EXIF, GPS, XMP or maker notes. Capture time is deliberately retained for naming and MediaStore date metadata.
- A persistent WorkManager queue, foreground progress notifications when permitted by Android, global pause/resume, per-photo cancel/retry, progress persistence, and MediaStore pending-row recovery. A paused photo restarts from its intact private original.
- English, Russian and Armenian interface resources; system light/dark mode; original mirrorless-camera adaptive launcher icon, including a monochrome version on Android 13+.
- No app internet permission and no cloud processing.

## Optional Gemma vision recommendations (experimental)

The standard photo pipeline does not need a model. For optional on-device style recommendations:

1. Obtain the official **Gemma 3n E2B IT LiteRT preview** model from [Google on Hugging Face](https://huggingface.co/google/gemma-3n-E2B-it-litert-preview), accepting its model terms. Download `gemma-3n-E2B-it-int4.task` (3,136,226,711 bytes). Verify the SHA-256 against the source's file details before using it; this implementation pins `a7f544cfee68f579fabadb22aa9284faa4020a0f5358d0e15b49fdd4cefe4200` (the matching file fingerprint reported in public mirrors).
2. In RawFlow Settings, choose **Import Gemma model** and select the local file. The model is copied with progress, checked against the pinned size and checksum, and stored privately. It can be removed from Settings. No model is bundled.
3. Open a photo, tap **Suggest a style**, then review and optionally apply the suggestion. The model receives only an oriented, downscaled image and a narrow style-selection prompt. Invalid model responses are rejected rather than applied. The deterministic processor remains the only component that changes exported pixels.

The Android runtime is pinned to MediaPipe Tasks GenAI 0.10.35 (Java API, to avoid changing the existing Kotlin build toolchain). See [the API source](https://github.com/google-ai-edge/mediapipe/tree/v0.10.35/mediapipe/tasks/java/com/google/mediapipe/tasks/genai/llminference). Gemma requires an ARM64 device with ample available RAM; CPU inference may be slow. MediaPipe's LLM API is in maintenance mode and needs future migration to LiteRT-LM. Model installation and inference have not been exercised on a device; native model/runtime bugs can still cause failure. All other functions work without importing a model.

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

