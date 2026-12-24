<p align="center">
  <img src="icon.png" alt="ClearCut" width="128" />
</p>

<h1 align="center">ClearCut</h1>

[![Version](https://img.shields.io/badge/version-3.82.0-89dceb)](https://github.com/SysAdminDoc/ClearCut/releases)
[![License](https://img.shields.io/badge/license-MIT-a6e3a1)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android-cba6f7)

<p align="center">
  <a href="https://ko-fi.com/X8K126YVER">
    <img height="42" src="https://storage.ko-fi.com/cdn/kofi2.png?v=3" alt="Buy me a coffee on Ko-fi" />
  </a>
</p>

<p align="center">
  <sub><em>If ClearCut makes editing easier, a coffee helps fund the testing and maintenance behind each release.</em></sub>
</p>

ClearCut is a video editor for Android phones and tablets. You get a multi-track timeline, keyframes, color grading, GPU effects and transitions, an audio mixer and on-device AI tools, and it exports up to 4K. It's free and open source under the MIT license. There's no account to make and no ads or analytics. Your projects stay on your device.

<p align="center">
  <img src="artifacts/clearcut-atelier-editor.png" alt="ClearCut editor with video, audio and text tracks on the timeline" width="360" />
</p>

## How it compares

Adobe Premiere and CapCut are two of the best-known mobile editors. Going only by what their own pages say, this is where ClearCut differs:

- **Older phones.** Premiere on Android needs Android 13 or later and at least 5 GB of RAM, according to [Adobe's launch post](https://blog.adobe.com/en/publish/2026/09/22/adobe-premiere-expands-android-fast-powerful-easy-mobile-video-editing). ClearCut runs on Android 8.0 and later.
- **No credits or points.** Premiere's [Play listing](https://play.google.com/store/apps/details?id=com.adobe.premiere&hl=en_US) says you pay for Firefly credits to use its generative AI. CapCut's upgraded Pro plan comes with 1,200 AI points, per its [pricing change page](https://www.capcut.com/help/pricing-change). ClearCut's working AI tools run on the phone and don't use credits of any kind.
- **Keyframes and beat detection.** Adobe's September 2026 launch post lists both as coming soon for Premiere on Android. ClearCut has both now.
- **Timeline files.** ClearCut exports OTIO, FCPXML and EDL files that desktop editors can open, at no cost. The [interchange guide](docs/interchange.md) says what each one carries.
- **Open source.** All of ClearCut's code is on GitHub under the MIT license.

## Install

GitHub Releases is the only place ClearCut is published. There's no app store listing.

1. Open the [latest release](https://github.com/SysAdminDoc/ClearCut/releases/latest).
2. Download the APK that matches your device. Most phones and tablets need **arm64-v8a**. If you're not sure, the universal APK runs on every supported device, but it's about four times larger.
3. Open the APK on your phone. Android asks you to allow installs from your browser or file manager the first time.

| File ends with | Size in v3.82.0 | For |
| --- | --- | --- |
| `-arm64-v8a.apk` | 89 MB | Most phones and tablets |
| `-armeabi-v7a.apk` | 91 MB | Older 32-bit ARM phones |
| `-x86_64.apk` | 105 MB | x86_64 Chromebooks and emulators |
| `-x86.apk` | 105 MB | 32-bit x86 emulators |
| `-universal.apk` | 348 MB | Any supported device |

ClearCut needs Android 8.0 or newer and a GPU with OpenGL ES 3.0. A new version installs over the old one and keeps your projects. **Settings > About > Installed build** shows which APK you have.

If you want ClearCut to tell you when a release is out, turn on **Settings > Updates > Check for updates**. It's off by default. When there's a new version, the notice names the APK built for your phone, with its size, and **Download** opens that file in your browser. If the release has no APK for your phone's ABI, it points you to the universal one. ClearCut never downloads or installs an update on its own.

### Verify the download

Each APK has a `.sha256` file beside it in the release. On Windows, this PowerShell line prints `True` when the APK matches:

```powershell
(Get-FileHash .\ClearCut-v3.82.0-arm64-v8a.apk).Hash -eq (Get-Content .\ClearCut-v3.82.0-arm64-v8a.apk.sha256).Split()[0]
```

On macOS or Linux, run `shasum -a 256 ClearCut-v3.82.0-arm64-v8a.apk` and check that the hash matches the first value in the `.sha256` file.

Every release since v3.74.108 is signed with the same certificate. If you have the Android SDK build tools, `apksigner verify --print-certs <apk>` should report this SHA-256 digest:

```
76cf4c647590f1dc17b37175b9dd65cac6d0a1e7ffff6a86f8ea8a29f67f75f6
```

Android won't install an update signed with a different key over an existing install, so a copy signed by anyone else can't replace yours as an update.

## Features

| Area | What you get |
| --- | --- |
| Timeline | Video, audio, overlay, text and adjustment tracks. Trim, split, slip, slide and roll, ripple delete, clip grouping, magnetic snapping, colored markers and 50 levels of undo |
| Speed and motion | Speed from 0.1x to 100x with ramp curves and 14 presets. Keyframes for position, scale, rotation, opacity and volume with 12 easing curves |
| Effects and transitions | 37 GPU transitions, 38 video effects, 18 blend modes and chroma key. Rectangle, ellipse, freehand and gradient masks with feathering and motion tracking |
| Color | Lift, gamma, gain and offset wheels, RGB curves, an HSL qualifier, `.cube` and `.3dl` LUT import, color matching between clips, plus a histogram, waveform and vectorscope |
| Audio | A mixer with pan, mute, solo and VU meters, 15 audio effects, voiceover recording, beat detection, auto-duck, EBU R128 loudness normalization and DeepFilterNet 3 noise reduction |
| Text and captions | Animated text, 10 animated title templates, caption styles, auto captions in English or any of 98 other languages (with the multilingual model), and SRT, VTT and ASS subtitle export |
| Export | H.264 on every device, with HEVC, AV1 and VP9 when the phone has a hardware encoder for them. 480p to 4K, 9 platform presets, file-size targets, GIF, frame grabs, audio-only and stem exports. Every finished file is read back and checked against the settings you picked |
| Timeline interchange | Export to OpenTimelineIO, FCPXML, CMX 3600 EDL or ClearCut's edit-decision JSON. Opening one of those files shows a preview of what carries over and which media is missing, then Import makes a new project from it, with missing clips left offline to relink |
| Projects | Autosave, version snapshots, templates, a 30-day trash, proxies for heavy footage, and Archive Transfer for moving a project to another device |
| Languages | English and Spanish, through Android 13+ per-app language settings |

### AI tools

Everything marked Yes runs on the phone. Some tools need a model download first, and you start that download yourself.

<!-- capability-registry:ai-tools:begin -->
| Tool | Engine | On-Device? |
|------|--------|------------|
| **Auto Captions** | ONNX Runtime Whisper: tiny.en for English, whisper-base int8 for 99 languages (separate downloads) | Yes |
| **Background Removal** | MediaPipe Selfie Segmentation (~1-7MB, ~30fps) | Yes |
| **AI Green Screen** | Planned: RobustVideoMatting requires model integration | Planned |
| **Object Removal** | LaMa-Dilated inpainting with rectangle, ellipse, and freehand mask rendering for stills and motion clips | Yes (explicit ~174 MB model download) |
| **Video Upscaling** | Planned: Real-ESRGAN requires model integration | Planned |
| **Frame Interpolation** | Planned: RIFE v4.6 requires the NCNN dependency | Planned |
| **Style Transfer** | Planned: AnimeGANv2 and Fast NST require model integration | Planned |
| **Stabilization** | Built-in offline motion analysis with bounded translation search and shared preview/export transforms | Yes |
| **Smart Reframe** | MediaPipe BlazeFace detection, EMA-smoothed crop trajectory, 3 strategies (stationary/pan/track) | Yes |
| **Tap-to-Segment** | Planned: SAM 2.1 Hiera Tiny with a MobileSAM fallback | Planned |
| **Scene Detection** | Content-aware frame difference analysis with auto-split | Yes |
| **Auto Color** | Histogram-based brightness/contrast/saturation/temperature | Yes |
| **HDR Encoder Feature Gate** | MediaCodecInfo.CodecCapabilities FEATURE_HdrEditing / FEATURE_HlgEditing | Yes |
| **Motion Tracking** | Template matching with position keyframe generation | Yes |
| **Audio Denoise** | DeepFilterNet 3 with spectral-gate fallback | Yes |
<!-- capability-registry:ai-tools:end -->

## Docs

- [Export](docs/export.md): presets, codecs, containers, stream-safe files and the check every export gets
- [Effects and color](docs/effects-and-color.md): every effect, transition, blend mode, mask and grading tool
- [Timeline interchange](docs/interchange.md): what OTIO, FCPXML, EDL and edit-decision JSON keep and drop
- [Privacy policy](docs/privacy-policy.md): what ClearCut stores and the few things that leave your phone
- [AI models](docs/models.md): every model, where it comes from and what it needs
- [Translating ClearCut](docs/translations.md): how to add or fix a language

## Current release

### v3.82.0 Working auto captions and checked exports

- Auto captions finally produce text, and quiet speech isn't thrown away anymore.
- Each project keeps its own SDR or HDR setting, and preview and export follow the same plan for it.
- Export history says whether each finished file matches what you asked for, and names anything that came out different.
- After a crash, the projects screen offers a redacted report you can save or copy straight into a GitHub issue.
- Loudness normalization follows EBU R128, beat detection reads the right tempo, and multicam sync no longer stalls on long clips.
- There's an EDL export with proper drop-frame timecode. FCPXML imports on phones again, and shared project archives and LUTs are checked much more carefully before anything is saved.
- Timeline, keyframe and mask handles grab what's under your finger.

Older versions are in [CHANGELOG.md](CHANGELOG.md) and on [GitHub Releases](https://github.com/SysAdminDoc/ClearCut/releases).

## Privacy and permissions

ClearCut doesn't have accounts, ads or analytics. Projects, media and edits stay in the app's private storage. The app only goes online for these, and each one starts with you:

- Downloading an AI model you picked.
- The update check, once you turn it on in Settings > Updates. It asks GitHub for the latest release and nothing else.
- MediaPipe's anonymous performance metrics, if you opt in under Settings > Privacy. Your frames never leave the phone.

The [privacy policy](docs/privacy-policy.md) has the details.

| Permission | Purpose |
|------------|---------|
| `RECORD_AUDIO` | Voiceover recording |
| `FOREGROUND_SERVICE` | Background export processing |
| `FOREGROUND_SERVICE_MEDIA_PROCESSING` | The export service's type on Android 15 and later |
| `FOREGROUND_SERVICE_DATA_SYNC` | The export service's type on Android 10 to 14, which don't have the media processing type |
| `POST_NOTIFICATIONS` | Export progress notifications |
| `INTERNET` | Model downloads, the opt-in update check and future opt-in provider APIs |
| `ACCESS_NETWORK_STATE` | Respect Wi-Fi-only model download settings |
| `VIBRATE` | Haptic feedback |

ClearCut opens media through the system Photo Picker (`ActivityResultContracts.PickVisualMedia`) and `ACTION_OPEN_DOCUMENT` only. It asks for none of the broad `READ_MEDIA_VIDEO`, `READ_MEDIA_IMAGES`, `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` or `WRITE_EXTERNAL_STORAGE` permissions, so per-file grants survive a background kill and Android 14's Selected Photos compatibility mode never kicks in.

Normal debug and release APKs leave out the dormant Nearby and local-network permissions. Only the side-by-side `streaming` preview build declares them, its backend isn't available yet, and normal builds can't request that access.

## Supported devices

- **Min SDK:** 26 (Android 8.0 Oreo)
- **Target SDK:** 37 (Android 17)
- **Required:** OpenGL ES 3.0
- **HEVC, AV1 and VP9 export:** offered only when the phone reports a hardware encoder for that codec

## Known limitations

- Track opacity carries through multi-sequence export, and all 18 fallback blend modes render distinctly. True source-over-destination blend math still needs a custom compositor, because Media3's public settings only expose alpha and transform.
- Reversed clips are pre-rendered through FFmpeg. A reversed clip longer than 5 minutes, or one on a device where FFmpeg can't run, exports playing forward, and the export sheet warns you before it starts.
- The scopes read the source clip at the playhead, before your color grade is applied.
- Model-backed green screen, upscaling, frame interpolation, style transfer and tap-to-segment remain dependency-gated. The AI table above is generated from the capability registry.
- Android Lint runs every source detector on the AGP 9 and Kotlin 2.4 toolchain, but there's warning debt to clear before lint can block a release.

## Build from source

### Requirements

- Android Studio Quail 4+ (2026.1.4+)
- AGP 9.4.1, Gradle 9.8.0, JDK 21
- Android SDK 37

```bash
# Debug build
./gradlew assembleDebug

# Isolated QA timeline instrumentation (application ID: com.novacut.editor.qa)
./gradlew :app:assembleQa :app:assembleQaAndroidTest
# JVM/lint gate for the QA-targeted test graph
./gradlew :app:testQaUnitTest :app:lintDebug

# Debug builds install detect-all StrictMode policies. Violations are log-only
# and are routed through AppLog; release builds do not install the policies.
# Headless JVM visual and accessibility verification (record or compare committed goldens)
./gradlew :app:recordJvmVisualVerification
./gradlew :app:verifyJvmVisualVerification
./gradlew :app:compareJvmVisualVerification
# Validate OTIO exports with the official OpenTimelineIO adapter.
# The pinned adapter is required: without it the gate exits non-zero rather
# than passing, because it cannot vouch for the output it never read.
python -m pip install -r scripts/requirements.txt
python scripts/verify_otio_exports.py --self-test
python scripts/verify_otio_exports.py app/build/exports
# Run instrumentation only on a dedicated QA device or emulator
./gradlew :app:connectedQaAndroidTest

# Release APKs (requires keystore.properties or env vars)
./gradlew assembleRelease

# Managed-device startup/editor performance gate
./gradlew :baselineprofile:pixel6Api37BenchmarkReleaseAndroidTest :baselineprofile:collectNonMinifiedReleaseBaselineProfile
# Regenerate the shipped profile and refresh the measured metrics baseline
python scripts/generate_baseline_profile.py
```

The regeneration script runs the non-minified profile collector and the benchmark variant on the managed API 37 Pixel 6, then atomically updates `app/src/main/baseline-prof.txt` and `scripts/baseline_profile_metrics.json`. The metrics file records the device fingerprint and the startup and frame percentiles the benchmark produced. Rerun the script after a deliberate startup or editor-flow change and review both files together. When an API 37 AVD is already booted, pass its serial to skip provisioning a managed device: `python scripts/generate_baseline_profile.py --connected-serial emulator-5554`.

The JVM visual lane drives the production dashboard, editor, export sheet and settings flow under Robolectric in dark and high-contrast dark modes. It keeps its reference images in `app/src/test/screenshots/` and runs the strict Compose accessibility validator on each captured screen. Use the record task only when an intentional UI change should update those references. The verify task is the normal CI gate.

Run the canonical API 37 QA baseline with:

```powershell
python scripts\run_api37_qa.py
```

This provisions a headless managed Pixel 6, runs every expected instrumentation case, and writes named JSON and text reports under `app/build/reports/connected-qa/`. It exits successfully only when all 38 expected cases are present and every non-passing result matches an explicit emulator assumption or optional-model skip. The accepted status is `PASS-WITH-ASSUMPTIONS`, not a generic green connected-test claim. The clean-image baseline before the gesture cases was 20 passes, six goldfish codec and player assumptions, one optional-model skip and zero regressions. The eight cases added since (clip slide, trim edge, timeline pinch and swipe, keyframe and mask handle drags, and the QA import, edit, undo and relaunch flow) pass on an API 37 emulator.

The QA-only tests live in `app/src/androidTestQa`, the source set Android Gradle builds for the `qa` test build type. They import a three-second 30 fps fixture through the share path, drive the editor with real touch input, and read each result back from the project's autosave and from the Version history panel.

`python scripts\ensure_api37_avd.py --launch` is still there when a reusable 16 KB page-size AVD helps with manual diagnosis. It starts headless, so no window opens. Set `ANDROID_HOME` or `ANDROID_SDK_ROOT` when the SDK isn't in the standard location.

### Manual QA: audio focus

Before release, check audio focus on a physical device:

- Start music in another app, open ClearCut, and play timeline preview. The other app should pause or duck while ClearCut plays.
- Connect headphones, start preview playback, then unplug them. Preview should pause instead of carrying on through the speaker.
- Start timeline preview, then start a voiceover recording. Preview should pause before recording starts, and focus should release when recording stops.
- Start a TTS preview, then leave the panel or close the editor. Preview speech should stop and other audio should be able to resume.

### Manual QA: Android 17 audio hardening

On an Android 17 device or emulator, turn on loud audio-hardening failures before checking editor audio paths:

```bash
adb shell cmd audio set-hardening throw
adb logcat | grep AudioHardening
```

With the editor activity visible, run TTS preview, start and stop a voiceover recording, then start an export. TTS preview and voiceover should still require visible editor interaction, and export should stay in the `mediaProcessing` foreground service without starting TextToSpeech, MediaRecorder, audio playback or audio-focus APIs from `ExportService`.

Then start preview playback and press Home. Playback should pause within a second (`adb shell dumpsys audio` lists no active player for the app) and still be paused on return. A voiceover running when you leave stops and keeps what it recorded.

### Dependency freshness

Dependency pins live in `gradle/libs.versions.toml`. Refresh the committed source-backed snapshot without changing pins, then run the offline gate:

```powershell
python scripts\refresh_dependency_freshness.py
.\gradlew.bat :app:testQaUnitTest --tests com.novacut.editor.DependencyFreshnessTest --tests com.novacut.editor.LintDetectorRatchetTest --no-daemon
```

A candidate upgrade has to be staged in the catalog and pass `python scripts\probe_dependency_upgrade.py --dependency <key> --version <candidate>` before it counts as current. The probe runs `testQaUnitTest`, `lintQa` and `assembleQa` with Gradle dependency verification set to `strict`. Held entries name the source-backed reason and the command that can unblock them, and the Benchmark beta is recorded separately from its stable alternative.

The committed snapshot has a 30-day review horizon. Check it without network access with `python scripts\check_dependency_freshness.py`. The report lists stale evidence apart from intentionally held or pre-release candidates, and it exits non-zero once the horizon is past.

### Release signing

Every published release since `v3.74.108` is signed with one self-signed key, recorded by certificate digest in `app/release-signing-identity.json`. Nothing else about the key lives in the repository: not the keystore, its passwords or its path.

That matters because Android refuses an in-place update when the signing certificate changes, and ClearCut keeps projects in app-private storage. A release signed with a different key would strand every installed user, with their projects still on the device and out of reach of the new install. So the release lane doesn't fall back to the debug key when no keystore resolves. `:app:verifyReleaseSigningIdentity` runs before `preReleaseBuild` and fails when the resolved certificate doesn't match the pinned digest, naming both fingerprints.

To build a release, create `keystore.properties` at the repository root (it's gitignored):

```properties
storeFile=path/to/your.jks
storePassword=yourpass
keyAlias=youralias
keyPassword=yourpass
```

Or export `CLEARCUT_STORE_FILE`, `CLEARCUT_STORE_PASSWORD`, `CLEARCUT_KEY_ALIAS` and `CLEARCUT_KEY_PASSWORD`.

**The keystore exists on one machine.** It isn't backed up off that machine, and no copy can be rebuilt from this repository or from a published APK. Until it's copied somewhere durable, losing that machine ends the update path for every existing install. It's a self-signed key only, with no certificate authority, EV certificate or notarization behind it.

### Release verification

Local release builds write a `.sha256` checksum and a `.signing-cert-sha256` certificate-fingerprint sidecar next to every APK. After building `debug`, `release` and the QA `androidTest` APK, write or refresh the sidecars, then run the single local release gate:

```powershell
python scripts\write_release_checksums.py --root app\build\outputs\apk
python scripts\write_apk_signing_fingerprints.py --root app\build\outputs\apk
python scripts\verify_release_artifacts.py
```

`verify_release_artifacts.py` checks Gradle and APK version metadata, checksum sidecars, APK signing fingerprints, 16 KB native-library alignment and the APK size budget. The fingerprint sidecar holds the signing-certificate SHA-256 digest that Android build-tools `apksigner` reports.

### APK size budget

Local release verification checks debug, release and androidTest APK sizes against `scripts/apk_size_baseline.json`, allowing 2 MB of growth per output. After an intentional dependency or asset-size change, refresh the baseline from a verified build:

```powershell
python scripts\check_apk_size.py --update-baseline
python scripts\check_apk_size.py
```

### Package identity and upgrade policy

ClearCut is the public product name. The Android application ID and source namespace are intentionally frozen at `com.novacut.editor`. It's the legacy technical identity that keeps the existing install lineage, not public branding. The machine-readable contract lives in `scripts/package_identity.json`, and the release gate checks it.

Keeping that ID and the pinned release certificate lets existing installs update in place and keeps app-private projects reachable. Provider authorities stay `${applicationId}.androidx-startup` and `${applicationId}.fileprovider`, and `.clearcut` and `.clearcut-template` files keep their document MIME associations.

The launcher actions use the same `${applicationId}` placeholder, so New Project and Open Recent resolve correctly for release and streaming packages. New Project returns to the project launcher before opening the template sheet, and Open Recent picks the most recently updated project.

If a future legal, ownership or distribution decision requires a different application ID, it must ship as a new install with an explicit export/import path. It must not pretend to be an upgrade. The current policy keeps the existing ID, so current users don't need a clean-install migration.

## Tech Stack

| Component | Technology |
|-----------|-----------|
| Language | Kotlin 2.4.10 |
| UI | Jetpack Compose + Material 3 (Catppuccin Mocha theme) |
| Video | Media3 1.11.1 (Transformer + ExoPlayer) |
| Effects | OpenGL ES 3.0 (37 GLSL transitions plus the effect shaders) |
| Audio DSP | Custom engine (EQ, compressor, chorus, delay, pitch shift) |
| Speech-to-Text | ONNX Runtime 1.28.0 (Whisper) |
| Noise Reduction | DeepFilterNet 3 (android-deepfilternet 0.0.8) + spectral-gate fallback |
| Beat Detection | Spectral flux onset detection |
| Loudness | EBU R128 / ITU-R BS.1770 measurement |
| Segmentation | MediaPipe Tasks Vision 1.0.0 |
| Video Matting | Planned (RobustVideoMatting, ONNX Runtime) |
| Object Removal | LaMa-Dilated (ONNX Runtime). Selected rectangle, ellipse, or freehand masks are rendered into still/video outputs |
| Upscaling | Planned (Real-ESRGAN) |
| Frame Interpolation | Planned (NCNN + Vulkan) |
| Style Transfer | Planned (AnimeGANv2 + Fast NST) |
| Stabilization | Built-in offline motion analysis with bounded translation search and shared preview/export transforms |
| TTS | Android System TTS (Piper via Sherpa-ONNX planned) |
| ASR acceleration target | Sherpa-ONNX v1.13.2 AAR + Moonshine v2 Tiny EN policy (native backend still gated) |
| Animated Titles | Lottie Compose 6.7.1 and Media3 Lottie overlay support |
| Startup performance | AndroidX Baseline Profile / Macrobenchmark 1.5.0-beta01 |
| Timeline Exchange | OpenTimelineIO / FCPXML / EDL export and guarded import preview |
| DI | Hilt / Dagger |
| Database | Room 3.0.1 (schema v10, migration chain 1→10) |
| Settings | DataStore Preferences |
| Architecture | MVVM, single-activity Compose navigation, StateFlow |

## Architecture

```
com.novacut.editor/
├── ai/                     # AI features (captions, scene detect, stabilize, auto-edit)
├── engine/                 # Core engines (77 injectable singletons across 208 files)
│   ├── VideoEngine          # Media3 playback + export
│   ├── AudioEngine          # Waveform extraction + PCM processing
│   ├── AudioEffectsEngine   # DSP chain (EQ, compressor, chorus, etc.)
│   ├── ShaderEffect         # GLSL fragment shader pipeline
│   ├── KeyframeEngine       # Bezier/hold interpolation
│   ├── ProjectAutoSave      # JSON serialization with format versioning
│   ├── ExportService        # Foreground service for background export
│   ├── BeatDetectionEngine  # Spectral flux onset + BPM estimation
│   ├── LoudnessEngine       # EBU R128 measurement + normalization
│   ├── NoiseReductionEngine # DeepFilterNet 3 + spectral-gate fallback
│   ├── FrameInterpolationEngine  # RIFE v4.6 slow-motion (stub)
│   ├── InpaintingEngine     # LaMa object removal (ONNX Runtime; frame/video output with audio retention)
│   ├── UpscaleEngine        # Real-ESRGAN video upscaling (stub)
│   ├── VideoMattingEngine   # RVM AI green screen (stub)
│   ├── StabilizationEngine  # Offline bounded motion analysis and shared transforms
│   ├── StyleTransferEngine  # AnimeGAN + Fast NST (stub)
│   ├── SmartReframeEngine   # Subject-tracking auto-crop
│   ├── TtsEngine            # Android System TTS voiceover synthesis
│   ├── LottieTemplateEngine # Animated title rendering
│   ├── FFmpegEngine         # FFmpegKitNext fallback processing engine
│   ├── SubtitleExporter     # SRT/VTT/ASS subtitle export
│   ├── GenerativeVideoPolicy # Cloud-only trust gates for large video generators
│   ├── TimelineExchangeEngine  # OTIO/FCPXML interchange
│   ├── ProxyWorkflowEngine  # 3-tier media management
│   ├── EditCommand          # Command-pattern undo/redo
│   ├── db/ProjectDatabase   # Room database with migrations
│   ├── whisper/WhisperEngine     # Built-in Whisper (ONNX)
│   ├── whisper/SherpaAsrEngine   # Sherpa-ONNX ASR target metadata + fallback
│   └── segmentation/        # MediaPipe selfie segmentation
├── model/                  # Data classes (Project, Clip, Track, Effect, etc.)
├── ui/
│   ├── editor/             # Main editor (EditorScreen, EditorViewModel, 40+ panels)
│   ├── export/             # ExportSheet, BatchExportPanel
│   ├── mediapicker/        # MediaPickerSheet
│   ├── projects/           # ProjectListScreen, ProjectTemplateSheet
│   ├── settings/           # SettingsScreen, SettingsViewModel
│   └── theme/              # Catppuccin Mocha theme
├── MainActivity.kt         # Single activity, Compose navigation, permission handling
└── ClearCutApp.kt           # Application class, notification channels
```

### Dependencies

Key external dependencies currently in `build.gradle.kts`:

<!-- capability-registry:dependencies:begin -->
| Dependency | Version | Purpose |
|-----------|---------|---------|
| ONNX Runtime | 1.28.0 | Whisper ASR and LaMa inpainting |
| MediaPipe | 1.0.0 | Selfie segmentation and smart reframe |
| Lottie Compose | 6.7.1 | Animated title templates |
| OkHttp | 5.5.0 | Model downloads and future opt-in provider calls |
| Media3 | 1.11.1 | Transformer, ExoPlayer, effects, and muxing |
| Coil Compose | 3.5.0 | Image and video thumbnails |
| Hilt / Dagger | 2.60.1 | Dependency injection |
| Android DeepFilterNet | 0.0.8 | On-device voiceover noise reduction |
| FFmpegKitNext / FFmpeg | 8.1.0 (FFmpeg 8.1.2) | LGPL FFmpeg paths not covered by Media3 Transformer |
| AndroidX Benchmark/ProfileInstaller | 1.5.0-beta01 / 1.4.1 | Baseline profile generation and installation |
| Sherpa-ONNX | 1.13.2 target | Future native Moonshine v2 ASR path (target) |
| SAM 2.1 ONNX | Targeted | Future tracked-mask path; MobileSAM fallback (target) |
<!-- capability-registry:dependencies:end -->

### Third-party notices

Open-source notices are in **Settings > Third-party notices > Open source licenses**. ClearCut's LGPL FFmpegKitNext 8.1.0 / FFmpeg 8.1.2 build is pinned by commit, build command, security patch, component revisions and AAR checksum in `third_party/ffmpeg-kit-next/native-lock.json`. Redistributed builds must keep the packaged license and the exact source-offer resources.

## License

MIT
