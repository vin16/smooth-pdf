# SmoothPDF Notes (120Hz Low-Latency Android Tablet PDF Annotator)

A native Android (Kotlin + Jetpack Compose) PDF note-taking app inspired by Freenotes, specifically tuned for Android tablets that advertise a 120Hz display but feel laggy or stuck at 60Hz when writing.

## How the 120Hz & Smooth Writing Tuning Works
1. **Window Display Mode Lock (`RefreshRateManager.kt`)**: Inspects `display.supportedModes` and locks `window.attributes.preferredDisplayModeId` & `preferredRefreshRate` to the highest refresh rate at native resolution (defeating adaptive LTPO 60Hz fallback).
2. **Surface Frame Rate Hint (`Surface.setFrameRate`)**: Explicitly requests fixed-source 120Hz on the drawing `SurfaceView`.
3. **Front-Buffer Rendering (`CanvasFrontBufferedRenderer`)**: Bypasses Android's double/triple-buffered SurfaceFlinger pipeline while writing, cutting 25–50ms of ink lag down to single-digit milliseconds.
4. **Unbuffered Input + Historical Sampling (`requestUnbufferedDispatch`)**: Reads raw digitizer coordinates between VSync intervals (`event.historySize`) so fast handwriting stays curved instead of polygonal.
5. **Jetpack Motion Prediction (`MotionEventPredictor`)**: Predicts 1 frame ahead of the stylus tip in the front buffer so ink sticks directly to the nib.
6. **Live Telemetry Pill (`120Hz | 120fps`)**: Shows your real active display Hz and rendered FPS inside the top toolbar so you can immediately verify if your tablet's OEM software is throttling the screen.

## How to Build & Install on Your Tablet
1. Unzip `SmoothPDFNotes_Android.zip` and open the `SmoothPDFNotes` folder in **Android Studio (Ladybug / Meerkat or newer)**.
2. Wait for Gradle Sync to finish.
3. Connect your Android tablet via USB (with **USB Debugging** enabled in Developer Options) and press **Run ▶**, or click **Build > Build Bundle(s) / APK(s) > Build APK(s)** to install the APK directly.

## Tablet-Side Checks If the Badge Still Shows `60Hz`
Some OEM skins (Xiaomi HyperOS, Lenovo ZUI, OnePlus OxygenOS) cap unknown apps to 60Hz unless configured:
- **Settings > Display > Refresh Rate**: Switch from *Adaptive/Auto* to *Custom/High (120Hz)* and enable SmoothPDF Notes in the per-app 120Hz toggle if your tablet has one.
- **Turn off Battery Saver**: Android automatically caps all displays to 60Hz whenever Battery Saver is active.

## Cloud Build via GitHub Actions (No Android Studio Needed)
1. Unzip this archive on your PC.
2. Create a new repository on https://github.com (public or private).
3. Upload the **contents inside** the `SmoothPDFNotes` folder (so `settings.gradle.kts`, `app/`, and `.github/` sit at the root of the repository).
4. Open the **Actions** tab in your GitHub repository and wait ~2–4 minutes for **Build SmoothPDF Notes APK** to turn green.
5. Click the completed run, scroll to **Artifacts**, download `SmoothPDFNotes-APK`, unzip it, and transfer `app-debug.apk` to your tablet to install.
