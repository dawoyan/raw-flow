# RawFlow Android: what is missing compared with the Mac app

Compared from the source code on 2026-12-27, and updated the same day with the new Mac features:

- Mac: `~/dev/RawFlow`, including its uncommitted changes
- Android: `~/android/raw-flow`, branch `rawflow-mobile-completion`, including its uncommitted changes
- Android side branch: `portrait-import-phone` in `~/android/raw-flow-portrait`

File names after "Mac:" show where the working version is. Paths are inside `~/dev/RawFlow/Sources`.
Items marked **(partly)** already exist on Android in a simpler form.
Items marked **NEW** were added to the Mac app on 27 December: batch edit, export of selected photos, white balance, the Look panel, presets, location, help and gradients. They build on the Mac. Only the batch edit was seen working in the app (Portrait on 8 photos), so try the others on the Mac before copying them.

## 0. First: bring the two Android branches together

These are already written in `portrait-import-phone`, but not in this folder. Merge them; do not write them again.
This branch has 4 commits that the other lacks, and the other has 23 that this one lacks. A trial merge shows a few conflicts.

- [x] Commit the unfinished Clean Portrait import here first. The same feature is also in the side branch, so compare the two versions.
- [x] Merge `portrait-import-phone`. It brings:
  - select several photos; process, save to a folder, share or delete them together
  - list view; select all, not processed, processed, liked or disliked
  - finding dark, backlit faces, and marking a face by hand
  - Clear haze slider for faces; eyes keep their real color
  - replace the original or save an `_RF` copy, with all metadata kept
  - hand-edited photos processed at up to 16384 px instead of 4096
  - copy debug info
- [x] Keep crop and straighten from this branch. The side branch does not have them.
- [x] Run the unit tests after the merge (offline JVM suite passed on 2026-12-28).
- [ ] Complete the physical-phone checks in `TESTING.md` after the merge.

## 1. High value: better pictures

- [ ] **Sony RAW (ARW).** Import skips all RAW files now. Decoder choice is described in `docs/ARW-support.md`. Mac: `Imaging/Imaging.swift`
- [ ] **NEW: White balance panel.** The first thing in the editor, above the looks. Android has only Warmth and Tint sliders. Mac: `Analysis/AutoWhiteBalance.swift`, `Imaging/HazeCastAnalyzer.swift`, `Imaging/NeutralCast.swift`, `RawFlowUI/ViewportInteraction.swift`
  - [x] Store red, green and blue gains in `Edits`, next to crop and straighten. Apply them in linear light before the other steps in `PhotoRenderer`. Old saved edits must still open.
  - [ ] **Auto.** Measure the unedited photo and use the first that is found: skin, cat or dog fur, gray and white areas, bright neutral areas. If skin already looks natural, change nothing.
  - [ ] **Dark photos.** Gray areas can be very dark. When the normal check finds too few pale areas, try again with a lower brightness limit (0.015 instead of 0.08), but only if red is close to green (0.85 to 1.12).
  - [ ] **Gray point.** A guarded 5 × 5 calculation and synthetic tests exist, but are not connected to the editor and have not been calibrated on real photos. The user taps something gray or white. Average 5 x 5 pixels of the unedited photo and make them neutral. Refuse clipped, nearly black or strongly colored points and say why. On a phone, show a scope with a magnified view above the finger, because the finger hides the point.
  - [ ] A gray point also sets Warmth and Tint to 0; otherwise that point would not stay gray.
  - [ ] **Reset** goes back to the camera's white balance.
  - [ ] Test photos: the 15 black-and-white cat photos used on the Mac (7685-7699). In a simulation, 14 lost their blue tint. The toy photos (7682-7684) must not change.
- [ ] **Skin color cast correction (partly).** A measured blue-cast correction and Color-tab Auto/Reset now exist; results on real portraits and device UI are UNVERIFIED. General Auto and gray-point work above remain. Mac: `Imaging/SkinTone.swift`
- [ ] **NEW: Skin warmth**, a slider that makes only the faces warmer or cooler. Android already has Face light. Mac: `skinWarmth` in `Imaging/Imaging.swift`
- [ ] **Teeth whitening**, found automatically, compared with the person's own skin color, and skipped when a hand covers the mouth. Mac: `Imaging/TeethWhitening.swift`, `Analysis/AutoEnhance.swift`
- [ ] **Measured eye brightness (partly).** Android always adds a fixed amount. Mac measures the eye whites first, so bright eyes do not glow. Mac: `Imaging/EyeBrightness.swift` *(builds, but not checked on photos yet)*
- [ ] **Animal color and white fur (partly).** Android has fur, light, color and eye sliders. Missing: removing a color cast using the fur and the scene, protecting white fur, lifting dull fur. Mac: `Analysis/AnimalDetail.swift`, `Imaging/NeutralCast.swift`
- [ ] **Full-size export (partly).** Edited photos are limited to 4096 px and by phone memory, and there is no setting for it. Process in tiles, and add size and JPEG quality choices. Mac: `ExportKit/ExportKit.swift`
- [ ] **Free crop (partly).** Independent edge sliders now allow asymmetric cropping; direct frame dragging, corner handles and ratios remain. Mac: `Core/CropRegion.swift`, `Imaging/CropRenderer.swift`

## 2. High value: library

- [ ] Group photos by date taken, import date, folder, file type or rating, with groups that open and close. Mac: `RawFlowUI/LibraryGrouping.swift`
- [ ] Sort by name and rating. Name sorting is implemented; rating sorting still needs star ratings.
- [ ] Star ratings 1-5, with filters for 3+, 4+ and 5 stars.
- [ ] Pick and Reject marks with filters. Like/dislike on Android is only for learning.
- [ ] Mark photos for export, with a checkbox that is always visible.
- [ ] Automatic tags (dog, beach, food), editable and searchable: implemented with the bundled labeler and a guarded migration; real-photo label accuracy and device workflow remain UNVERIFIED. The Mac search also finds place names. Mac: `Analysis/PhotoTagger.swift`, `Core/PhotoTags.swift`
- [ ] Save tags inside the exported photo as IPTC keywords. Mac: `ExportKit/ExportKit.swift`
- [ ] Put the first tag in folder-export names: implemented with per-day event/folder options and collision checks; actual document-provider export remains UNVERIFIED.
- [ ] Next/previous photo and a filmstrip in the editor. Mac: `RawFlowUI/FilmstripSelection.swift`

### Editing several photos

The side branch can already select several photos and process them with one look. Still missing:

- [ ] **NEW:** Ask what to do when some selected photos already have edits: Edit All, Skip Edited Photos or Cancel. The side branch always replaces them. Mac: `RawFlowUI/BatchEditor.swift`
- [ ] **NEW:** Undo the whole batch. Keep photos that were changed by hand after the batch.
- [ ] **NEW:** White balance for all selected photos, without changing anything else.
- [ ] **NEW:** Copy edits from one photo to the others: light, color and detail only. Do not copy crop, faces, eyes, masks or healing. Mac: `Analysis/BatchEdit.swift`
- [ ] **NEW:** Apply a saved preset to all selected photos.
- [ ] **NEW:** Use the word "selected" only for the current selection and "marked" for the export checkbox. On the Mac, "selected" meant both, so Export used the marked photos instead of the selected ones.

### Location

- [ ] **NEW: Set a location for one or several photos**, by address, place name, coordinates such as `40.1776, 44.5126`, or a tap on the map. Mac: `RawFlowUI/LocationPicker.swift`, `Core/PhotoLocation.swift`
  - [ ] Add latitude, longitude and place name to `Photo`, with a Room migration.
  - [ ] Address search: Android's own `Geocoder` needs no key, but check `Geocoder.isPresent()` first and run it in the background.
  - [ ] Map: decide first. Google Maps needs an API key and Google services. An OpenStreetMap library needs no Google key, but its map servers have usage rules.
  - [ ] "Use last" button, "Remove location", and a pin mark on photos that have a location.
  - [ ] Write the coordinates to the exported photo with `ExifInterface.setLatLong`.
  - [ ] Decide how this works with "Keep GPS location". On the Mac, a location set by the user is exported unless a separate switch is off, and the camera's own GPS is never exported.
  - [ ] Update the "On-device processing - No cloud" text and the privacy text: the map and address search use the internet, but photos are never sent.

## 3. Editor tools

- [ ] Revised Shadows, Highlights, Whites and Blacks curves are implemented and pass synthetic tests; real-photo comparison and automatic-look calibration remain UNVERIFIED.

- [ ] Small histogram at the top of Light, with draggable black and white points and a red edge when areas are pure white. **Do not copy warnings such as "low contrast":** the Mac had them and removed them, because on 18 real photos only half pointed at the real problem. Mac: `RawFlowUI/ToneHistogramView.swift`, `Imaging/ToneDiagnostics.swift`
- [ ] Tone curve and Midtones slider. Mac: `Imaging/ToneAdjustment.swift`
- [ ] Dehaze for the whole picture, and one-tap Fix Haze & Cast. The side branch clears haze only on faces. Mac: `Imaging/HazeCastAnalyzer.swift`
- [ ] **NEW: One Look panel.** Order the editor as: white balance, looks, crop, light, color, the rest. Mac: `lookSection` in `RawFlowUI/ContentView.swift`
  - [ ] Chips for the subject: AI Auto, Portrait, Animals, Nature, Snow, B&W, plus the looks only Android has.
  - [ ] Skin, eye, teeth and fur sliders right below the chips, shown only when they were found in the photo. Android has them in separate Face and Animal tabs.
  - [ ] A Style menu for Sony, iPhone, Pixel and the user's own presets.
- [ ] **NEW: Fixed looks keep exposure, white balance, skin and crop**, so Portrait and then Sony work together. On Android a look replaces every slider except crop and straighten. Exact values: `PhotoLook` in `Analysis/BatchEdit.swift`
- [ ] **NEW: Own presets**: save the current settings under a name, apply and delete them. Do not save exposure, gray point, faces or masks, because they differ for every photo. Mac: `RawFlowUI/PresetStore.swift`, `CustomPreset` in `Analysis/BatchEdit.swift`
- [ ] Separate saturation sliders for 8 colors (red, orange, yellow, and so on). Mac: `Imaging/ColorRecipeAdjustment.swift`
- [x] Redo. Android has only Undo. Mac: `Core/EditHistory.swift`
- [ ] Looks that Android lacks: Snow, and the Sony, iPhone and Pixel styles.
- [ ] Sharp 100% zoom. The Android editor zooms into a 1280 px preview, so focus cannot be judged.
- [ ] Color fringe removal and lens correction. Lens correction is useful mainly after RAW works.

## 4. Local editing and retouching

- [ ] Remove pimples is implemented as an opt-in face slider. Synthetic tests and an emulator fixture pass; Android export appearance and phone performance remain UNVERIFIED.

- [ ] **Subject mask that can be corrected (partly).** Android shows AI areas, but they cannot be painted or erased. Mac: `Analysis/SubjectVision.swift`, `Imaging/SubjectMaskRenderer.swift`
- [ ] Separate light, contrast, color and texture for the selected subject.
- [ ] **NEW: Edit the AI areas (partly)** *(new on 28 December, not built on the Mac yet)*. Android already has an AI areas overlay, marking a face by hand and rejecting a wrong face. Mac: `Core/PhotoArea.swift`, `Analysis/AreaDetector.swift`, `RawFlowUI/AreaOverlay.swift`
  - Preview implemented in Android 0.5.10: drawn and detected areas, local effects, subject mask sizing, and saved removal/undo. Unit tests pass; touch interactions, AI suggestions and teeth detection still need phone and real-photo verification before checking off the feature.
  - [ ] Show areas as separate items, on the photo and in a list: faces, eyes, teeth, animals, nature, sky, objects and the subject. Solid line: changed now. Dashed line: found, but not used.
  - [ ] Tap an area to select it. Drag it to move, drag a corner to resize, or use Smaller and Larger. The subject mask grows and shrinks at its edge.
  - [ ] Delete an area, so the photo is no longer changed there. Extend the existing face rejection to eyes, teeth and animals. Undo brings it back.
  - [ ] Draw a new area, not only a face. The user chooses the type, or leaves it to AI.
  - [ ] AI suggests a type with its certainty, and a better box if it has one. The user can accept it, change it or cancel. ML Kit face detection, object detection and image labeling are already in the app: run them on the drawn part only.
  - [ ] Change the type of an existing area, for example from Face to Animal.
  - [ ] Animal, nature, sky and object areas carry their own effects and density, with the same controls as gradients. Face, eye and teeth areas use the existing sliders.
  - [ ] Save areas as fractions of the uncropped photo. Looks and presets must not delete drawn areas.
  - [x] Tests: an area changes only its place, deleting restores the photo there, and old saved edits still open. Mac: `Tests/CoreTests/AreaTests.swift` in `~/dev/RawFlow`
- [ ] **NEW: Gradients with an arrow** *(builds on the Mac)*. Mac: `Core/LocalGradient.swift`, `Imaging/GradientRenderer.swift`, `RawFlowUI/GradientOverlay.swift`
  - [ ] Draw the arrow first: 100% where it starts and behind it, fading to 0% at the tip. Show the area in red until an effect is chosen.
  - [ ] Then choose the effects with chips. A second tap removes the effect.
  - [ ] Select a gradient in the list or by its numbered pin on the photo, and delete it.
  - [ ] Effects: light, contrast, highlights, shadows, warmth, tint, saturation, clarity, texture, dehaze. One gradient can have several.
  - [ ] Edit later: tap a gradient in the list to show its arrow again. Drag either end to change length and direction, or the middle dot to move it.
  - [ ] Density (0-100%) for the whole gradient, a slider (-100 to 100) for every effect, add an effect, remove one effect or the whole gradient, turn it off, flip it.
  - [ ] Many gradients on one photo; where they overlap, they add up. Looks and presets must not delete them.
  - [ ] Store both ends as fractions of the uncropped photo, so crop, preview and export agree. Old saved edits must still open.
  - [ ] Strength of a pixel: 1 minus its position along the arrow, limited to 0-1, times the density. Mix the original and changed pixel by that amount in linear light. This fits the row-by-row `PhotoRenderer`.
  - [ ] Light at 100 is 2.5 stops on the Mac; the other scales are in `GradientRenderer.swift`. Clarity and texture need a blurred copy, sized from the photo, as Android's own clarity does.
  - [ ] Touch: dots at least 48 dp, two fingers still zoom, and a magnified view while a dot is dragged.
  - [ ] Tests: full effect at the start, no change at the tip, half in the middle, and undo restores a removed gradient. Mac: `Tests/CoreTests/GradientTests.swift` in `~/dev/RawFlow`
- [ ] Local areas: oval, rectangle and brush.
- [ ] Healing brush and removing small objects. Mac: `Imaging/RetouchEngine.swift`
- [ ] Healing with pixels from another photo.
- [ ] **Clean Portrait (partly).** Android can only import a finished PNG. Mac removes background people and objects itself. Mac: `Imaging/CleanPortraitEngine.swift`, `~/dev/RawFlow/docs/CleanPortrait.md`. The LaMa and RF-DETR models need Android versions; measure memory and speed on the phone before building the screens.

## 5. Merging photos

Android's Photo stack takes 2-5 JPEGs of the same size and corrects only small shifts.

- [ ] HDR merge for different exposures, and Crisp merge for different focus. Mac: `Imaging/PhotoMerger.swift`, `Imaging/MergeShaders.swift`
- [ ] Correct rotation and perspective between photos, and handle moving subjects automatically. On Android the user draws a box.
- [ ] More than 5 photos (Mac takes up to 20), if memory allows.
- [ ] 16-bit result. Useful only after RAW and full-size processing work.

## 6. Choosing the best photos

- [ ] Find dark, overexposed and blurred photos. Mac: `Analysis/Analysis.swift`
- [ ] Group similar shots taken within seconds and suggest the best one. Mac: `RawFlowUI/BatchCull.swift`
- [ ] Show the Sony focus point and face boxes, and warn when focus missed the face. The focus point is in camera files, so it may be missing from copied JPEGs.

## 7. Import and export

- [ ] Import from a memory card or a whole folder, with "Today's photos" and "Only new". Android skips duplicates, but the user has to choose the files. Mac: `ImportKit/ImportKit.swift`, `ImportKit/ImportHistory.swift`
- [ ] Look through all chosen photos before exporting.
- [ ] **NEW (partly):** Export exactly the selected photos, whatever is marked. The side branch can save or share the selected photos, but only after they are processed.
- [ ] Wide color (Display P3). Android converts edited photos to sRGB.

## 8. Help

- [ ] **NEW: Help pages** for every feature, with search. The Mac has 24 short pages; copy the text for features Android has and leave out the rest. Mac: `RawFlowUI/HelpContent.swift`
- [ ] **NEW: A ? icon next to each control** with one or two sentences and a link to its page. On a phone, open it as a sheet from the bottom. Mac: `RawFlowUI/HelpViews.swift`
- [ ] Translate the help into Russian and Armenian, like the rest of the app.
- [ ] Add a test that every slider has a help text.

## Not worth copying to the phone now

- Video import: Mac only lists videos and cannot play or export them.
- Moving RAW files from the card to Trash: risky on a phone, wait until RAW import is proven.
- Installing the app from a script: Android already installs a normal app.
- Keyboard shortcuts and the Mac sidebar layout.
- Separate red, green and blue black point and white balance sliders: too many for a small screen.

## Android already has these; Mac does not

Keep them when copying Mac features:

- background blur, lip color, and separate background sliders
- bird and horse recognition
- Bright, Vivid and Portrait + Nature looks
- PNG import
- learning from like/dislike
- Gemma style suggestions
- background queue with pause and retry
- Russian and Armenian

## Suggested order

1. Merge the branches (0). Selecting several photos comes from there, and most new items need it.
2. White balance: Auto and gray point (1)
3. Look panel, looks that keep other edits, and own presets (3)
4. Teeth, eyes and skin warmth (1)
5. Batch edit: undo, skip edited photos, copy edits, white balance (2)
6. Location (2)
7. Free crop and full-size export (1)
8. Gradients, then AI areas (4), after crop, because all of them place things on the photo
9. Ratings, tags and grouping (2)
10. Help, once the screens above are settled (8)
11. RAW (1), the largest job
12. Everything else
