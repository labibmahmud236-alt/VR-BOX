# Credits and third-party notices

VR Box Player is built on the work of these projects. Nothing here is claimed as original.

## 360° panoramas — Poly Haven (CC0 1.0)

All 12 environment images are from [Poly Haven](https://polyhaven.com) and are dedicated to the
public domain under **CC0 1.0 Universal**. Each was tonemapped to sRGB JPEG and downscaled to
4096×2048 for this app; the originals are linked below.

| In app | Asset | Author | Source |
|---|---|---|---|
| Sea Beach | spiaggia_di_mondello | Greg Zaal | https://polyhaven.com/a/spiaggia_di_mondello |
| Above the Clouds | wasteland_clouds_puresky | Poly Haven | https://polyhaven.com/a/wasteland_clouds_puresky |
| Snowy City | winter_evening | Poly Haven | https://polyhaven.com/a/winter_evening |
| Skyscraper Rooftop | homecoming_center_rooftop | Poly Haven | https://polyhaven.com/a/homecoming_center_rooftop |
| Riverside | monbachtal_riverbank | Poly Haven | https://polyhaven.com/a/monbachtal_riverbank |
| Mountain Top | kloppenheim_06 | Greg Zaal | https://polyhaven.com/a/kloppenheim_06 |
| Forest | je_gray_02 | Jarod Guest | https://polyhaven.com/a/je_gray_02 |
| Night City | shanghai_bund | Poly Haven | https://polyhaven.com/a/shanghai_bund |
| Starry Sky | satara_night_no_lamps | Poly Haven | https://polyhaven.com/a/satara_night_no_lamps |
| Desert Sunset | rogland_sunset | Poly Haven | https://polyhaven.com/a/rogland_sunset |
| Waterfall | crystal_falls | Poly Haven | https://polyhaven.com/a/crystal_falls |
| Cozy Home Theater | pretville_cinema | Poly Haven | https://polyhaven.com/a/pretville_cinema |

Notes: "Above the Clouds" is a pure-sky cloud panorama (`wasteland_clouds_puresky`). "Cozy Home
Theater" is a small vintage cinema interior (`pretville_cinema`). They are the closest CC0
assets available and are labelled here so nobody is misled.

## Hand tracking — Google MediaPipe

* **MediaPipe Tasks Vision** (`com.google.mediapipe:tasks-vision:0.10.14`) — Apache License 2.0.
  https://github.com/google-ai-edge/mediapipe
* **Hand Landmarker model** `hand_landmarker.task` (bundled in `assets/`) — MediaPipe Hand
  Landmarker (full) model, distributed by Google under the MediaPipe model terms / Apache 2.0.
  https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task

## Browser engine — Mozilla GeckoView

* **GeckoView** `140.0.20250707120347` (`org.mozilla.geckoview:geckoview`), including the
  Gecko browser engine, SpiderMonkey and the embedded `omni.ja` resources — Mozilla Public
  License 2.0. https://github.com/mozilla/geckoview
* The browser is the real Firefox engine; YouTube and web pages are rendered by Mozilla's code.

## Video playback — Android Media3

* **Media3 ExoPlayer / Extractor / Common** 1.5.1 — Apache License 2.0.
  https://github.com/androidx/media

## Camera pipeline — AndroidX CameraX

* **CameraX** core / camera2 / lifecycle / view 1.4.2 — Apache License 2.0.
  https://developer.android.com/jetpack/androidx/releases/camera

## AndroidX / Kotlin

* AndroidX Core, AppCompat, Activity — Apache License 2.0. https://developer.android.com/jetpack
* Kotlin standard library — Apache License 2.0. https://kotlinlang.org

## Design notes

* The stereo rendering and lens distortion pass follow the well-known Cardboard-style
  approach (two eye viewports + barrel distortion via Brown-Conrady polynomial). Google's old
  Cardboard SDK sample code and documentation were the reference; no Cardboard SDK code is
  bundled (the SDK is no longer published as a Maven AAR).
* The `VirtualDisplay` + `Presentation` + `ImageReader` technique for capturing a View into a
  GL texture is a widely used Android pattern (for example in FPV-drone and VNC/remote-display
  apps). Implementation here is original.

## License of this app

The original source code in this repository is released under the MIT License.
Third-party components listed above remain under their own licenses.
