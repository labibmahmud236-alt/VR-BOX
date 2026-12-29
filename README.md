# VR Box Player

An Android app that turns a phone inside a simple VR box (cardboard-style, rear camera facing
your hand) into a VR video player, a VR web browser with the real Firefox engine and a set of
real 360° environments. You control everything with hand gestures in front of the rear camera —
no controller, no keyboard, no Android dialogs inside VR.

Kotlin · OpenGL ES 3.0 stereo renderer · MediaPipe Hand Landmarker (on-device) · Media3
ExoPlayer · Mozilla GeckoView (Firefox engine) · CameraX · minSdk 26 (Android 8.0), target 35.

---

## Version 1.1.0 changes

* **Fixed: black VR screen.** ExoPlayer was called from the GL thread, which throws
  "Player is accessed on the wrong thread". That exception aborted GL setup, so nothing was ever
  drawn inside VR. `VideoPlayer` now posts every player call to the main thread and the GL
  thread reads cached values.
* **Fixed: invisible floating screen.** `ScreenMesh.rebuild()` skipped the first build when the
  values equalled the defaults, so the screen had zero-size vertices and the UI, overlay and
  video screen could not be seen. It now always builds on the first call.
* Renderer hardening: each shader is created separately (a missing video-texture extension no
  longer blocks the whole renderer), a failing session tick or draw call is logged instead of
  stopping the frame, and the scene placeholder is visibly dark blue, not black.
* **New: in-app updater** (GitHub Releases check, update window, download with progress,
  installer hand-off). See "Updating the app".

## ⚠️ Test status — read this first

**This project was compiled and packaged in a cloud build machine. It has NOT been run on a
real phone or in a real VR box.** There was no device and no emulator available while it was
written. Version 1.1.0 fixes the black-screen bugs reported from a real phone, but the fix was
checked by code reading and a clean build only — not on a device. That means:

* The APK builds cleanly (`assembleDebug` / `assembleRelease` → `BUILD SUCCESSFUL`) and is signed.
* Unit-level logic (finger geometry, pinch detection, smoothing, matrix math, repo parsing) was
  written carefully but no automated test suite was run on a device.
* **Nothing visual, no camera pipeline, no GeckoView page load and no video playback was
  observed by the author.** First run on a phone should be considered a test run: open the app,
  grant permissions, run hand calibration, then try each section. If something fails, the log
  (`adb logcat -s VRBoxRenderer VRBoxGl VRBoxSession VRBoxBrowser VRBoxHand VRBoxVideo ...`)
  names the component.

Things most likely to need a tweak on a first device run, honestly:

1. **Hand cursor feel.** Hand-to-cursor mapping uses a 33° half-FOV in front of the rear camera.
   Use Hand Calibration (reach / speed / smoothing) to tune it to the phone and your box.
2. **Browser output.** GeckoView renders through a `VirtualDisplay` → `Presentation` →
   `ImageReader` into a GL texture. This is a known technique, but it depends on the phone
   allowing private virtual displays (`OverlayManager` / Android 10+ blocks some variants). If
   the browser shows the loading screen forever, this is the first suspect.
3. **YouTube sign-in.** Google blocks sign-in from embedded browser engines such as GeckoView
   ("This browser or app may not be secure"). YouTube watch pages normally play without
   signing in; a Google account sign-in inside the in-VR browser is expected to fail. The app
   reports the page as-is; it does not try to bypass Google's policy.
4. **Lens distortion fit.** The barrel distortion (k1 = 0.30·strength, k2 = 0.25·strength at
   strength = 100%) is a generic Cardboard-like profile. Every box lens differs; the Settings
   slider lets you reduce it until the image is sharp edge to edge.
5. **Camera opening.** Hand tracking uses the **rear** camera. A box with a closed back makes
   hand tracking impossible. Cut an opening or use a box that has one. The camera sees your hand
   from the back of the phone, so gestures are detected in the real world; the cursor is
   smoothed on screen (there is no mirrored preview on the VR screen, which would be useless to
   look at).
6. **Performance.** 60 fps is the target and the renderer skips work when the device gets hot
   (it drops the browser capture rate and hand-tracking frame rate and shows a "HOT" chip).
   Actual frame rate was not measured on hardware.

---

## What is inside

### Start screen (normal 2D activity, shown outside the box)
* One-time permissions: camera, microphone (optional, voice typing), video access, and
  "All files access" (needed to delete videos from inside VR, where no system dialog can be
  tapped). A status list shows what is still missing.
* **Hand calibration**: live rear-camera preview with the 21 hand landmarks, the raw index
  fingertip crosshair, "HAND DETECTED / NO HAND", pinch indicator and sliders for hand reach,
  hand speed and cursor smoothing. Saved permanently.
* **Enter VR** button.
* **In-app updater** (see "Updating the app" below): the app checks GitHub Releases on every
  launch. If a newer version is published, an "Update available" window opens with the release
  notes and an **Update now** button. It downloads the new APK and opens the Android installer;
  tap **Install** there and the app is updated in place. **Check for updates** next to the
  version number runs the same check on demand.

### Inside VR
Everything below is drawn on a virtual screen in front of you and placed against the selected
360° scene.

**Hand gestures** (rear camera, on-device, MediaPipe Hand Landmarker):

| Gesture | Action |
|---|---|
| Point your index finger at a button | Move the cursor (smoothed) |
| Pinch thumb + index | Click |
| Pinch and move | Scroll lists, drag sliders, pan web pages, seek videos |
| Open palm held 1 second | Show / hide the menu overlay |
| Swipe left / right with an open hand | Browser: back / forward. Video: previous / next |
| Closed fist held 1 second | Recenter the view |
| Hold still and look at a button for 2 seconds | Gaze cursor click (optional toggle in Settings) |

Hand tracking appears as a small "hand" indicator; when no hand is visible for 2.5 s the HUD
shows "NO HAND — use gaze", and the cursor switches to head gaze (dwell 2 s) if gaze fallback is
enabled. Left/right hand, cursor speed, sensitivity and smoothing are in Settings.

**Home** – big tiles: Videos, YouTube, Browser, 360° Scenes, Settings; plus a short "how to"
card. Feed: current scene, clock, hand status, battery.

**Videos (local)**
* Scans all shared storage, including **Download** and every subfolder (Android 11+ media index
  + direct folder walk when all-files access is granted; FAQ: hidden folders are skipped).
* Grid with real thumbnails (generated off the UI thread), search box with English + Bangla
  keyboard, sort by name / date / size, folder filter chips.
* Player: play / pause, seek bar (drag = pinch + move), 10 s skip, volume, next / previous,
  subtitles from a sibling `.srt` / `.vtt` file (toggle), resume where you stopped, screen
  size and distance, curvature (flat ↔ curved), **modes 2D / 3D SBS / 180° / 360°**, delete
  with a large in-VR confirmation.
* 180° / 360° videos are mapped on a sphere; a side-by-side 3D video is split per eye.

**YouTube** – opens `https://www.youtube.com/` in the in-VR browser (GeckoView). See the
sign-in note above.

**Browser** – real Firefox engine (GeckoView):
* Tabs (open / switch / close / new tab), address bar with in-VR keyboard, back / forward /
  reload, bookmarks (add / open / remove, persisted), history (recorded per page, open / clear).
* In-VR keyboard: English QWERTY and **বাংলা (অ-ঔ, ক-হ, matras, ৎ ং ঃ ঁ ্)** layouts, plus voice
  input (Android speech recognizer, needs microphone + internet; it is a real dialog behind a
  tiny system activity auto-answered by the app's accessibility-free flow — if voice input is
  blocked on a device the keyboard still works).
* **Extension manager**: install an extension from its AMO URL (a `.xpi` link or an add-on
  page), or from `.xpi` files in Downloads, enable / disable / remove, with a list and status
  messages. Install confirmation prompts raised by GeckoView are auto-accepted because the
  install always starts from an explicit button press in VR. Extensions requiring Android
  permissions GeckoView cannot grant will fail with a message. Built-in system extensions are
  hidden.
* Page content is captured at up to 1280×720; the capture rate is reduced when the device is
  hot or battery is low.

**360° Scenes** – 12 real equirectangular panoramas from Poly Haven (CC0 1.0), downscaled to
4096×2048 and bundled in the APK, selectable at any time, plus a "Scene dim" slider so the UI
stays readable. See "Scenes" below for honest notes on two of the titles.

**Settings**
* Lens distortion (0–150 %), eye distance (IPD 50–75 mm), screen size, screen distance,
  curvature, screen brightness (render-time multiplier; it does not change system brightness),
  scene dim, hand sensitivity, cursor smoothing, left/right hand, camera FPS (10/15/20/30),
  gaze fallback, show head-grid? no — recenter, resolution scale (75/100/125 %, useful on hot
  phones), show FPS counter, "About / permissions" info panel.

---

## Scenes (12 real CC0 panoramas, Poly Haven)

All images are genuine equirectangular HDRI panoramas from Poly Haven, tonemapped and resized
to 4096×2048 JPEG (quality 0.86). No synthetic, stretched or AI-generated images.

| In app | Poly Haven asset | Author | Note |
|---|---|---|---|
| Sea Beach | `spiaggia_di_mondello` | Greg Zaal | |
| Above the Clouds | `wasteland_clouds_puresky` | Poly Haven | **Honest note:** a pure-sky cloud panorama, not a camera shot taken from above a cloud layer — no such CC0 panorama was found. |
| Snowy City | `winter_evening` | Poly Haven | |
| Skyscraper Rooftop | `homecoming_center_rooftop` | Poly Haven | |
| Riverside | `monbachtal_riverbank` | Poly Haven | |
| Mountain Top | `kloppenheim_06` | Greg Zaal | |
| Forest | `je_gray_02` | Jarod Guest | |
| Night City | `shanghai_bund` | Poly Haven | |
| Starry Sky | `satara_night_no_lamps` | Poly Haven | |
| Desert Sunset | `rogland_sunset` | Poly Haven | |
| Waterfall | `crystal_falls` | Poly Haven | |
| Cozy Home Theater | `pretville_cinema` | Poly Haven | **Honest note:** a small vintage cinema interior (Pretville film set), not a modern home theater — the closest CC0 interior found. |

Every asset is CC0 1.0 (public domain dedication). Full source links are in
[`CREDITS.md`](CREDITS.md) and in `app/src/main/assets/scenes.json`.

---

## Deviations from the original plan (and why)

1. **Cardboard SDK.** Google stopped shipping the Cardboard SDK as a Maven AAR (it is NDK-only
   source now). The same result is implemented directly: per-eye viewports, eye offsets from the
   IPD setting, head tracking from the Android fused rotation-vector sensor and a barrel
   distortion pass (Brown-Conrady style) in the fragment shader. There is no QR-code device
   profile; lens distortion and IPD are explicit sliders.
2. **GeckoView version.** GeckoView `140.0.20250707120347` is used (published on Mozilla's
   Maven). Newer nightlies pull dependencies that are not on public Maven.
3. **Browser capture.** GeckoView is a `View`; inside a GL-only VR surface it is rendered into a
   `VirtualDisplay` → `Presentation` → `ImageReader` and uploaded as a GL texture. Touch is sent
   via `PanZoomController.onTouchEvent`, text via `SessionTextInput.onCreateInputConnection`,
   install prompts via a Java `PromptDelegate`.
4. **Release key.** The release APK in the GitHub release is signed with a locally generated
   keystore that is **not** committed (see `.gitignore`: `keystore.properties`, `*.jks`). With
   the same key not present, later builds of the repo fall back to the debug key, which is
   installable but is a different signature — uninstall before installing such a build, and the
   in-app updater only works between builds with the same signing key.
5. **MainActivity layout** is built in code (no XML layouts beyond themes) to keep the number of
   resource files small; the in-VR UI is a Canvas-drawn 1280×720 bitmap toolkit with hit
   testing, drawn in the same resolution units as the browser virtual display.

---

## Building

Requirements: JDK 17, Android SDK with platform 35 and build-tools 35.0.0, an ARM phone
(arm64-v8a or armeabi-v7a; x86 emulators will not have GeckoView/MediaPipe native libs).

```bash
# point Gradle at the SDK (one of these)
export ANDROID_HOME=/path/to/android-sdk
# or create local.properties with: sdk.dir=/path/to/android-sdk

./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
```

Release signing is optional. Without `keystore.properties` the release APK is signed with the
debug key. To sign with your own key, create `keystore.properties` in the project root
(git-ignored):

```properties
storeFile=/absolute/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

Dependencies come from `google()`, `mavenCentral()` and `https://maven.mozilla.org/maven2/`
(GeckoView). No NDK is needed: MediaPipe and GeckoView ship prebuilt `.so` files for both ABIs.
The APK is ~205 MB because GeckoView carries two ABIs of the Firefox engine.

## Installing on a phone

1. Copy the APK to the phone (or open the GitHub release link on the phone) and allow
   "Install unknown apps" for the browser/file manager when asked.
2. Open **VR Box Player** (2D screen), press **Grant permissions** and allow Camera,
   Microphone, Video access and All-files access (the last opens a system settings page).
3. Press **Hand calibration**, hold your hand in front of the rear camera, tune the sliders,
   then **Back to VR**.
4. Put the phone into the VR box in landscape. Put the box on; the screen shows two lens views.

## Updating the app

VR Box Player updates itself from its own GitHub Releases page
(`https://github.com/labibmahmud236-alt/VR-BOX/releases/latest`, `UpdateManager.kt`):

1. On every launch the 2D setup screen asks the GitHub API for the newest release (its tag is
   the version, for example `v1.1.0`; an `.apk` asset must be attached; the release body is the
   "What's new" text). It is compared with the installed version.
2. When the release is newer, the **Update available** window opens: version, size, what's new,
   and **Update now** / **Later**. "Later" closes the window; the next launch offers it again.
3. **Update now** downloads the APK to
   `Android/data/com.vrbox.player/files/Download/updates/` with a progress bar (no storage
   permission needed) and checks the downloaded size against the release asset.
4. The first time, Android asks to allow "install unknown apps" for VR Box Player; the app
   opens that settings page, and when you come back it continues automatically.
5. Android's installer opens. Tap **Install** and the app is replaced in place — inside the app,
   no browser and no file manager are needed.

Honest limits:
* An update only installs over the old version when both APKs are signed with the **same key**.
  The GitHub release APKs are signed with the same release key, so they update each other.
  A build made locally with the debug key cannot replace the release build (uninstall first).
* The update check needs internet. The APK is downloaded from GitHub; the app does not verify
  the APK signature by itself — Android does that at install time and refuses a mismatched APK.
* This flow (check, download, installer hand-off) was compiled and reasoned through but **not
  run on a phone** by the author, like the rest of the app.
* To publish an update: raise `versionCode` / `versionName` in `app/build.gradle.kts`, build
  `assembleRelease`, and create a GitHub release whose tag is `v<versionName>` with the APK
  attached.

## Permissions

| Permission | Why |
|---|---|
| CAMERA | Rear-camera hand tracking |
| RECORD_AUDIO | Voice typing in the in-VR keyboard |
| READ_MEDIA_VIDEO / READ_EXTERNAL_STORAGE | Local video library |
| MANAGE_EXTERNAL_STORAGE | Delete videos from inside VR without a system dialog; find videos in Download and all folders |
| INTERNET, ACCESS_NETWORK_STATE | Browser and YouTube |
| HIGH_SAMPLING_RATE_SENSORS | Head tracking |
| REQUEST_INSTALL_PACKAGES | In-app updater: open the Android installer for the downloaded APK |
| WAKE_LOCK, MODIFY_AUDIO_SETTINGS | Keep screen on; audio focus / volume |

All hand processing is on-device (MediaPipe). Nothing is sent anywhere by this app.

## Project layout

```
app/src/main/java/com/vrbox/player/
  MainActivity.kt         2D setup, permissions, calibration overlay
  VrActivity.kt           immersive GLSurfaceView host
  core/AppPrefs.kt        all persisted settings
  hand/HandTracker.kt     CameraX + MediaPipe hand landmarks (background thread)
  hand/GestureEngine.kt   pinch, drag, palm, fist, swipe, cursor mapping
  vr/HeadTracker.kt       fused rotation-vector sensor, recenter
  vr/VrRenderer.kt        stereo renderer, distortion, sphere/screen/OES shaders, cursor
  vr/VrSession.kt         interaction state machine, page routing, overlays
  vr/ScreenMesh.kt        flat ↔ curved quad grid + ray intersection
  ui/UiCanvas.kt, Icons.kt, Pages.kt   in-VR Canvas UI toolkit and pages
  media/VideoPlayer.kt, VideoRepository.kt   ExoPlayer + media library
  browser/GeckoBrowser.kt, AllowPromptDelegate.java   GeckoView tabs, capture, extensions
  core/SceneRepository.kt 12 scene list from scenes.json
  core/SoundFx.kt          click / success / error tones
  core/VoiceInput.kt       speech recognizer bridge
  update/UpdateManager.kt  GitHub release check + APK download for the in-app updater
app/src/main/assets/      scenes.json, scenes/*.jpg, hand_landmarker.task
```

## License

App source: MIT (see `LICENSE` if present, otherwise treat as MIT). Third-party components keep
their own licenses — see [`CREDITS.md`](CREDITS.md).
