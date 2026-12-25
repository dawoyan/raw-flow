# RawFlow 0.2.1 verification

On 2026-12-24, the debug APK and instrumented test APK compiled, JVM tests passed, and all three instrumented tests passed on an Android 14 ARM64 emulator. Real camera files, a physical device, model inference and production signing remain unverified.

## Automated tests

JVM tests:
- Existing streaming copy/hash round trip.
- Aspect-ratio-preserving downscaling, no upscaling, memory pixel budget.
- Histogram mean/percentile/clipping calculations.
- Bounded tone correction and monochrome channel equality.
- JPEG/HEIF magic-byte detection and rejection of RAW/AVIF masquerading as accepted types.
- Deterministic output naming, unique reprocessing revisions.
- Gemma style allowlist validation.

Instrumented tests:
- v1 catalog migration preserves rows and exported URIs.
- Cancellation/retry guards reject stale worker revisions.
- JPEG export transforms orientation and strips GPS without altering input.
- Thumbnail decoding preserves aspect ratio and limits edge length.

## Device acceptance checklist

- [ ] Install debug build on an Android 12 (API 31/32) and Android 15+ phone. Verify application launch and the new adaptive icon on multiple launchers.
- [ ] Upgrade over v0.1.0 with the same signing key. Existing catalog and exports remain accessible.
- [ ] Import a batch of real Sony full-size JPEGs through Imaging Edge Mobile, Photo Picker and Files. Duplicate imports create no duplicate jobs.
- [ ] Import a HEIF image, a damaged JPEG, an ARW and a small JPEG. Verify correct handling and explanatory status.
- [ ] Scroll a library of 100+ photos; thumbnails show actual photos with correct orientation and do not block the main thread. Check portrait, landscape, dark mode, and Armenian/Russian layouts.
- [ ] Open photos, toggle original/output, share/open exports, filter/search, reprocess, then remove from app library. Original camera files and exported JPEGs remain.
- [ ] Pause during optimization and during MediaStore writing, resume and verify no extra or partial export. Cancel active/queued work, retry, rotate, kill/relaunch the app and reboot. Verify no stale worker can publish a cancelled revision.
- [ ] Simulate low storage during import and processing; reclaim space and retry. Terminate during import, relaunch and verify journal/recovery behavior.
- [ ] Verify notifications with permission granted and denied; open progress notification to reach library. Test Android foreground-service restrictions.
- [ ] Compare 24/42/61 MP Sony JPEGs at each output limit, measure memory/time, inspect color and sharpness. Confirm long-edge/pixel budget and no upscaling.
- [ ] Inspect exported JPEG with an independent EXIF/XMP/IPTC reader. Confirm GPS and other source metadata absent; capture time is deliberately retained in filename and MediaStore.
- [ ] Select the existing shared Gemma model on an appropriate phone; reject incomplete models and test cancellation and disconnection. Verify inference works with airplane mode, produces a valid style, waits for user confirmation, and returns gracefully if unavailable. Test a low-memory/unsupported device.
- [ ] Verify app manifest permissions and signed release with the user's chosen production key.

## 0.3.0 additions still to check on a phone

- [ ] A backlit face outdoors: AI Auto picks Portrait + Nature, brightens the face, and leaves its color natural against a vivid background.
- [ ] "AI areas" lines up with skin, eyes, lips and background for one face, a group, a profile and a small distant face.
- [ ] Sliders follow the finger; the saved photo matches the preview; Undo, rotation and reopening keep the slider positions.
- [ ] Upgrade over 0.2.18 keeps the library (database version 4 to 5).

## 0.4.0 additions still to check on a phone

- [ ] Real cats, dogs and birds: the animal is recognized, "AI areas" covers it in orange, and the eyes are roughly right.
- [ ] A person holding a pet: the person keeps smooth skin, the pet gets clear fur, and neither is taken for the other.
- [ ] A black animal stays black; a photo without animals shows the hint on the Animal tab.

## 0.5.0 additions still to check on a phone

- [ ] A dark face in front of a window is found; if not, "Mark the face yourself" works.
- [ ] Replace original: the system asks once, the gallery keeps date, place and position; declining saves a copy.
- [ ] The copy appears next to the original with `_RF` in its name.

## 0.5.2 additions still to check on a phone

- [ ] Backlit face at a window: brown eyes stay brown, sockets are not blue, and "Clear haze" removes the milky look without darkening the face.
- [ ] Real blue and green eyes keep their color with the Eyes slider at 100.

## 0.5.3 additions still to check on a phone

- [ ] Long press or Select, then each group (not processed, processed, liked, disliked) selects the right photos; "Only selected" shows them.
- [ ] Delete "From the whole phone": Android asks once, original and `_RF` copies are in the trash, unrelated photos stay. Declining deletes nothing.
- [ ] Export to a folder and share with 20+ photos; process 20+ photos with one look.
- [ ] The selection bar fits in Armenian and Russian, upright and sideways.
