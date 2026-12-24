# RawFlow 0.2.0 verification

The source environment used for implementation did not have an Android SDK or installed Gradle. The Gradle wrapper download was blocked by network restrictions. Therefore no successful Android compiler, emulator, device, model, or release-signing test is claimed. The tests below are included for execution by CI or on the developer's machine.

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
- [ ] Install the correct official Gemma model on an appropriate phone; reject truncated/altered models, test cancellation and deletion. Verify inference works with airplane mode, produces a valid style, waits for user confirmation, and returns gracefully if unavailable. Test a low-memory/unsupported device.
- [ ] Verify app manifest permissions and signed release with the user's chosen production key.

