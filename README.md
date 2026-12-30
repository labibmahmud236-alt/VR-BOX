# VR Box Player

An Android app that turns a phone inside a simple VR box (cardboard-style, rear camera facing
your hand) into a VR video player, a VR web browser with the real Firefox engine and a set of
real 360° environments. You control everything with hand gestures in front of the rear camera —
no controller, no keyboard, no Android dialogs inside VR.

Kotlin · OpenGL ES 3.0 stereo renderer · MediaPipe Hand Landmarker (on-device) · Media3
ExoPlayer · Mozilla GeckoView (Firefox engine) · CameraX · minSdk 26 (Android 8.0), target 35.

---

## Version 1.3.0 changes

* **Faster update download.** The updater now downloads the APK (~190 MB) over 6 parallel HTTP
  range connections at the same time instead of one connection. Each part retries from the
  byte where it stopped, so a dropped connection does not restart the whole file. It first asks
  the server whether range requests work; if not, it falls back to one resumable stream.
* The download window now shows downloaded MB, total MB and the current speed (MB/s).
* The finished file is still checked against the release asset size before the installer opens.
* Not device-tested, like the rest of the app — see the test status below.

## Version 1.2.0 changes

* **Your own background pictures.** The Backgrounds page now has a **My picture / Add picture**
  card. Pick any picture from the phone (photo picker) on the 2D setup screen (**Choose
  background**) or from inside VR; it becomes the background behind the screens. The 12 built-in
  360° scenes are still there, plus a **Scene dim** slider. Custom pictures are shown as a large
  flat backdrop (stretched panoramas look wrong on a sphere); a 360° panorama still works best
  as a built-in scene.
* **Multi-screen (1–3 floating screens).** Home → **Multi-screen** opens a panel to open 1, 2 or
  3 screens around you (side by side). Each screen is an independent app window (its own page:
  Videos, Browser, YouTube, Backgrounds, Settings, Player), so you can e.g. keep the Browser on
  the right and the file list on the left and look from one to the other. **Arrange mode** adds a
  **Move screen** bar (drag to move it around you / up and down) and a **Size** corner (drag to
  resize it or move it nearer / farther) on each screen, plus an **X** to close an extra screen.
  Screen 0 still follows the Screen size / distance sliders in Settings. Layout is saved.
* **Mouse-arrow pointer instead of a ring.** The cursor is now a mouse-pointer arrow. It is shown
  whenever the hand is in front of the rear camera, also when you point at empty air (the arrow
  floats in front of you along the hand ray), so you can see that the camera sees your hand. It
  turns yellow while clicking.
* **Air scroll.** Hold index + middle finger up (ring and little finger folded) and move your
  hand up / down to scroll lists and web pages in the air. Pinch still clicks and pinch + move
  drags (sliders, lists, web pages, seek).
* **Bluetooth (or USB) mouse support.** Connect a mouse (Bluetooth settings), enter VR, and use
  it without the camera: move = pointer, left button = click / pinch-drag, wheel = scroll lists /
  web pages / video volume, right button = back. Hand and mouse work together — the device you
  used last controls the pointer. The system mouse pointer is hidden; the VR arrow shows it.
* Not device-tested, like the rest of the app — see the test status below.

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
written. Version 1.3.0 speeds up the update download (parallel range requests). Version 1.2.0
added custom background pictures, multi-screen windows with move / resize
handles, the arrow pointer, air scroll and Bluetooth mouse control — all checked by code reading
and clean debug + release builds only, not on a device. That means:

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
* **Choose background**: pick a picture from the phone to use as the VR background (or keep the
  built-in 360° scenes).
* **Enter VR** button.
* **In-app updater** (see "Updating the app" below): the app checks GitHub Releases on every
  launch. If a newer version is published, an "Update available" window opens with the release
  notes and an **Update now** button. It downloads the new APK and opens the Android installer;
  tap **Install** there and the app is updated in place. **Check for updates** next to the
  version number runs the same check on demand.

### Inside VR
Everything below is drawn on floating screens in front of you (1–3 of them) and placed against
the selected background (360° scene or your own picture).

**Pointer**: a **mouse-pointer arrow** shows where your hand (or mouse) points. The arrow is the
cursor; it is visible in the air even when you are not pointing at a screen, so you can always
see that the camera sees your hand. When no hand is visible for 2.5 s the HUD shows "HAND NOT
DETECTED" and, if gaze fallback is enabled, looking at a button for 2 seconds clicks it.

**Hand gestures** (rear camera, on-device, MediaPipe Hand Landmarker):

| Gesture | Action |
|---|---|
| Point your index finger | Move the arrow pointer (smoothed), in the air or on a screen |
| Pinch thumb + index | Click |
| Pinch and move | Drag sliders, scroll lists, pan web pages, seek videos |
| Two fingers up (index + middle), move up / down | Scroll lists and web pages in the air |
| Open palm held 1 second | Show / hide the menu overlay |
| Swipe left / right with an open hand | Browser: back / forward. Video: previous / next |
| Closed fist held 1 second | Recenter the view |
| Hold still and look at a button for 2 seconds | Gaze cursor click (optional toggle in Settings) |

**Mouse** (Bluetooth or USB mouse connected to the phone): the device you used last controls the
pointer. Mouse: move = pointer, left button = click / drag, wheel = scroll (lists, web pages,
video volume), right button = back. The Android mouse pointer is hidden; the VR arrow is shown.

**Home** – big tiles: Videos, YouTube, Browser, Backgrounds, Settings, Multi-screen, Hand setup,
Exit VR; plus a short "how to" hint. Chips: current background, hand / mouse status, FPS.

**Backgrounds** – the 12 built-in 360° scenes (`360° Scenes` tile is now `Backgrounds`), a
**My picture** card for your own picture from the phone (Pick / Add picture), and the Scene dim
slider. Custom pictures are shown on a large flat backdrop behind the screens.

**Multi-screen** – Home → **Multi-screen**:
* **1 / 2 / 3 Screens**: opens that many floating screens around you (preset positions left /
  centre / right). Every screen is an independent app window: browse in one, watch a video in
  another, open Settings or Backgrounds in the third. Look left / right with your head to see
  them.
* **Arrange mode**: while it is on, every screen shows a **Move screen** bar (top centre —
  pinch + drag to move it around you and up / down), a **Size** corner (bottom right — pinch +
  drag to make it bigger / smaller and nearer / farther) and, on extra screens, an **X** to close
  it. **Finish layout** (bottom left) leaves arrange mode. Layout is saved between sessions.
* Dialogs, the keyboard and the browser toolbar appear on the screen you are pointing at.
* Screen 0 keeps following the **Screen size** / **Screen distance** sliders in Settings.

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

**360° Scenes / Backgrounds** – 12 real equirectangular panoramas from Poly Haven (CC0 1.0),
downscaled to 4096×2048 and bundled in the APK, selectable at any time, plus the user's own
picture (photo picker; saved as a content URI and shown on a flat backdrop) and a "Scene dim"
slider so the UI stays readable. See "Scenes" below for honest notes on two of the titles.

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
   `Android/data/com.vrbox.player/files/Download/updates/` with a progress bar, downloaded MB
   and speed (no storage permission needed). Since v1.3.0 it uses 6 parallel HTTP range
   connections, so the large APK arrives faster; each part retries from its last byte. The
   downloaded size is checked against the release asset before the installer opens.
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
  MainActivity.kt         2D setup, permissions, calibration overlay, background picture picker
  VrActivity.kt           immersive GLSurfaceView host + Bluetooth mouse input
  core/AppPrefs.kt        all persisted settings (incl. window layouts, custom background)
  hand/HandTracker.kt     CameraX + MediaPipe hand landmarks (background thread)
  hand/GestureEngine.kt   pinch, drag, two-finger scroll, palm, fist, swipe, cursor mapping
  vr/HeadTracker.kt       fused rotation-vector sensor, recenter
  vr/VrRenderer.kt        stereo renderer, 1–3 windows, distortion, sphere/backdrop/OES, arrow pointer
  vr/VrSession.kt         interaction state machine, multi-window routing, overlays, mouse + hand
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
