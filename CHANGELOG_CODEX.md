# Codex changelog

## Android 0.5.18 — local Gemma guidance

- Added a fixed photography guide to each local Gemma style request, covering the available styles, natural skin and optional face edits. Available scene measurements are labeled as estimates. This supplies context to the existing model; it does not train it or replace the separate local feedback feature.
- Automatically find either supported Gemma filename in Documents/Shared when file access was already granted, while respecting an explicit disconnect. Updated the English, Armenian and Russian explanations.
- `testDebugUnitTest`, `assembleDebug`, and all five PhotoViewer tests on the managed Android 14 emulator passed. The emulator test simulates model availability; actual model loading, inference and phone performance remain unverified.

## Final validation — Android 0.5.17

- `testDebugUnitTest` and `assembleDebug` passed. The full managed Android 14 emulator suite passed with five fixture-dependent tests skipped; the private eight-photo blemish detector test passed separately with temporary fixtures.
- UNVERIFIED: phone performance, end-to-end Android appearance on the private portraits, real-photo tag accuracy and saving to a real document provider. No private fixture is included in the shipped APK.
- GitHub rejected the branch push because the existing credential lacks the `workflow` scope for a workflow change already in the branch history. The versioned APK is saved locally; release upload has not been completed.

## Unreleased — tags and event-based folder exports

- Added Room migration 6→7, background on-device tags, editable tags that automatic tagging cannot overwrite, and a separate name/tag search dialog. Tag ordering favors people and animals; labels do not infer gender.
- Folder exports now prompt for per-day events and optional day folders, remember the chosen event and previous folder, choose a first-tag filename and avoid existing names. Gallery `_RF` names are unchanged; PNG exports retain their PNG format.
- JVM naming, collision, Unicode, tag and alias tests passed. Android 14 managed-emulator tests passed for migration from versions 1 and 6, manual-tag protection and the event dialog. The tag worker ignores photos removed during tagging and skips ML Kit for images under its 32-pixel minimum. UNVERIFIED: real-photo tag accuracy, actual Storage Access Framework folder exports on a device, and folder-provider collision behavior.

## Unreleased — opt-in pimple removal

- Added the Remove pimples slider, default off. A face/eye-guided detector analyses original-resolution face crops on demand, finds small red spots, and retains normalized color-difference tiles for preview and export. It avoids guessed faces and preserves the source file.
- Synthetic tests pass for the red spot, mole, red line, zero strength and strip rendering. A Gradle-managed Android 14 emulator exercised the original-crop/detection path on eight private JPEG copies, finding regions in the designated portrait. Separately, manually positioned crops were inspected locally at full resolution; no private photos are committed or bundled in the app.
- UNVERIFIED: visual quality of the Android-rendered exports, phone performance, and identical face detection after process restart. Local JVM checks used manually estimated eye positions, not the Android detector's exact landmarks. Optional private emulator assets require the `rawflowPrivateFixtures` Gradle property.

## Unreleased — tonal controls

- Replaced Shadows, Highlights, Whites and Blacks with luminance-dependent stop curves, using an interpolated lookup table. Local shadow/highlight adjustments share those curves. Positive shadow lift moderates color strength.
- JVM tests pass against the supplied reference values and gray ramps for all slider positions. Saved slider values now render differently. UNVERIFIED: skin and highlight appearance across other photos and phone performance.
- Later compared five supplied JPEG copies with the previous renderer in a local JVM harness. The new curves preserved darker shadows without an obvious overall exposure change; no automatic-look values were changed. Face masks were manually approximated, so the Android detector's actual results and phone performance remain UNVERIFIED.

## Unreleased — measured skin white balance

- Measure central skin of the largest face and use luminance-preserving linear gains for Portrait and Portrait + Nature. Added Color-tab Auto and Reset, and scale automatic gains with strength.
- Apply the same gains to smoothing, noise and background blur layers and the skin-color target. Existing 10-, 14- and 15-field scenes remain readable.
- JVM unit suite passes, including gain examples and a synthetic smoothing/white-balance check. UNVERIFIED: the color controls on a device and whether all lighting situations produce natural skin.
- Later inspected the five local JVM comparisons with the new automatic skin balance enabled. Skin appeared warmer in these samples; masks were manually approximated and do not verify ML Kit face detection, device controls or other lighting.

## Unreleased — Android quality upgrade (in progress)

- Started Step 1 with a standalone grayscale Sobel energy and gradient-direction measurement. It makes no quality or rejection decisions and is not connected to the app.
- UNVERIFIED: real-photo sharpness, noise compensation, motion/focus classification, and device performance. Representative labeled fixtures are missing.
- Existing ML Kit and model download paths remain in the app and do not yet satisfy the requested offline-only rule. Do not treat this work as an offline-only build.
- Verified the standalone measurement with four synthetic JVM tests using Gradle offline. No debug APK was built for this incomplete step.

## Unreleased — AI areas overlay

- Removed the green whole-frame background fallback from the AI areas overlay. Undetected pixels are transparent; detected eye, lip, skin and animal masks retain their colors. Photo rendering masks are unchanged.
- Verified three synthetic JVM tests and one Android emulator bitmap test. Dog detection and the supplied screenshot's source photo remain UNVERIFIED; the screenshot is not the original photo.
- The existing app still contains ML Kit and a model-download path and therefore does not meet the offline-only requirement. No detector was invoked in the new emulator test.

## Unreleased — TODO progress

- The post-merge JVM unit suite passed offline. The physical-phone checklist remains open.
- Added an isolated gray-point calculation with guards for clipped, dark and strongly colored 5 × 5 patches, plus four synthetic JVM tests. This is not connected to the editor; its thresholds and real-photo results are UNVERIFIED. Auto white balance, the touch picker, magnifier and reset UI remain outstanding.

## Unreleased — crop and face feedback

- Added independent left, top, right and bottom crop-edge controls, persisted with edits and used for preview, export and coordinate mapping. Existing centered crop and straighten settings remain readable. Edge sliders do not yet provide draggable crop handles or aspect-ratio presets.
- Disabled automatic face-specific smoothing, tone, lighting, haze and eye adjustments for newly generated looks. The global color recipe is unchanged; previously saved edits are preserved and may still contain the earlier face adjustments.
- The complete JVM suite and an asymmetric bitmap crop test on an Android 14 emulator passed. Crop controls and face appearance on real portraits remain UNVERIFIED.

## Unreleased — reference face investigation

- Added an optional emulator diagnostic using Android's built-in offline `android.media.FaceDetector`; user-supplied fixture images are not bundled. On the supplied 960×1280 target and 964×1280 reference, the detector found one face in each, with approximately 23 and 184 pixels of eye spacing, respectively.
- Reference-guided detail alignment, identity-preserving enhancement and its UI are not implemented. Enhancement quality and performance remain UNVERIFIED. The production editor still uses ML Kit elsewhere and does not yet comply with the offline-only requirement.

## Unreleased — reference face prototype

- Added an experimental, offline Android reference-detail prototype using the platform face detector and bounded luminance-detail transfer. It is not connected to the app UI or export pipeline.
- Ran the prototype on the supplied images on an Android 14 emulator and saved `Results/face-reference-candidate.png`. Changes were confined to the detected face region, with channel changes no larger than 5/255. Visual inspection showed only a subtle change; meaningful deblurring and identity/expression preservation are UNVERIFIED. This is not a completed feature.

## Unreleased — choose a face reference

- Added an experimental screen from the photo viewer to select a clearer reference photo, select a detected reference and target face, compare the face crop and whole image, and save a new PNG. Original inputs are not overwritten. The saved image is capped at 4096 pixels on its longest side and 12 megapixels.
- Uses Android's platform face detector for this workflow and runs decoding, detection, detail processing and saving away from the UI thread. It does not identify people: the user selects corresponding detected faces.
- Offline JVM suite and three Android emulator tests passed with the user's two photos, including selecting the reference thumbnail, preview, comparison and saving. The test injects the reference file rather than driving Android's document picker; picker integration is UNVERIFIED. The enhancement remains subtle, and true deblurring and identity/pose fidelity are UNVERIFIED. Existing unrelated ML Kit/download code remains in the app.
