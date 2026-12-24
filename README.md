# RawFlow Mobile — early preview

RawFlow is an Android 12+ app, application ID `com.davoyans.rawflow`. This is an **incomplete stage A preview**, not the finished app.

The preview receives JPEG shares and Photo Picker selections, copies files into private storage while hashing them, records a Room queue, and uses WorkManager to save an unchanged JPEG copy to Pictures/RawFlow. It attempts to remove GPS EXIF metadata from the output. ARW and non-JPEG files are not processed. The original file is not modified.

Important limitations: optimization and image analysis are not implemented; the output is an unchanged JPEG image, not an improved photo. Full metadata privacy has not been verified. Foreground processing, progress notifications, pause/cancel, robust interrupted import recovery, complete restart and low-storage handling, HEIF, EXIF-based naming, styles, gallery controls, Gemma, translations, and most requested tests are not implemented. Do not rely on this preview for production or sensitive photos. Image quality and behavior on a real device have not been verified.

Build with JDK 17 and the Android SDK:

```sh
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest
```

The release build is signed with the local Android debug key for preview installation only. It is not suitable for production distribution or stable upgrades. A production release needs a securely managed signing key. No model or network permission is included.
