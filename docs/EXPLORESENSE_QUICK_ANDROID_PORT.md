# ExploreSense — Android real-map Qt Quick port boundary audit

2026-12-31, source b058022cafb127ba02c596c0b5887f0dd2ef8e67.
The Linux real-map smoke and Android standalone fixture package gate passed.
Do not infer Android Drape compatibility from either independently.

## Actual code boundaries

| Existing source | Constraint for Android Qt Quick |
|---|---|
| Root CMakeLists.txt | Qt component discovery excludes PLATFORM_ANDROID; Quick Drape target is desktop-only; native SDK added on Android. |
| android/sdk/src/main/cpp/CMakeLists.txt | Existing shared Android SDK links map and platform with a broad JNI layer. |
| android/sdk/src/main/cpp/app/organicmaps/sdk/core/jni_helper.cpp | JNI_OnLoad eagerly resolves numerous app.organicmaps.sdk Java classes, including map objects, HTTP, sockets and logs. Cannot simply load the full SDK in the standalone Qt package without those classes. |
| android/sdk/src/main/cpp/app/organicmaps/sdk/platform/AndroidPlatform.cpp | Platform initialization sets application context, APK resources, writable/private/temp directories and a Java-dependent GUI task loop. Several device, power, network and storage operations depend on Java. |
| libs/platform/platform_android.cpp | Resource scope r reads assets/ from the APK through ZipFileReader; not a desktop resource directory. System fonts are enumerated from /system/fonts. |
| android/sdk/src/main/cpp/app/organicmaps/sdk/Framework.cpp | Current rendering creation is based on a Java Surface with Android OpenGL/Vulkan context factories; Qt Quick has its own surface and graphics context. |
| qt/quick_prototype/drape_source.cpp | Reuses common Framework and Qt offscreen factory on Linux; currently assumes desktop resource setup. |
| libs/exploresense_platform/CMakeLists.txt | Existing platform-independent storage, terrain and cache adapters are reusable; not a replacement for the remaining legacy Platform implementation. |

## Recommended implementation order (experimental, no migration yet)

1. Define a minimal Android Qt runtime bootstrap alongside the old JNI host,
   with explicit app-private resource, settings, temporary and writable paths,
   correct worker/GUI task ownership, deterministic startup/shutdown and
   no production workspace. Keep one Framework instance and one platform
   singleton per process. Do not create fake app.organicmaps.sdk UI classes
   just to satisfy eager JNI loading. Audit which Android-specific link
   symbols are needed by map and its transitive dependencies.
2. Build a separate opt-in native target for the common map/terrain core and
   the Qt Quick renderer. Keep existing Android SDK and Qt Widgets targets
   unchanged. Use actual Android platform defines, no Linux impersonation.
   Evaluate the Qt SDK's NDK r27c compatibility with existing stop_token
   compile/link probe and other C++23 dependencies; if necessary align
   the native build with a compatible Qt/NDK pair before packaging.
3. Retain existing Android resource ZIP semantics for an initial map APK:
   build matching World/WorldCoasts and renderer assets in CI, package them
   in the expected assets layout, pass the actual APK path to the resource
   reader. Verify registration/version and available styles/fonts. Do not
   install or modify existing user maps; no download permission in the
   first real-map prototype.
4. Use the shared Qt frame source/consumer interface and existing Qt context
   factory with initial target size, sequence and lifetime contract.
   Validate context sharing and worker thread ownership on actual Android.
   Do not route frames through Java bitmap readback or the existing
   Java Surface renderer at the same time.
5. Implement the minimum Qt-host services for bootstrap: task dispatch,
   resource paths and lifetime, local settings and time/locale, explicit
   unavailable results for unsupported device functionality. Network
   requests must fail closed in this experimental package; no fake
   successful operations. Reuse portable Core/Platform/Sensor APIs.
6. Native link gate and fully audited isolated real-map APK. Verify actual
   map registration, geometry, pan, zoom, rotation, touch, keyboard,
   compact layout, suspend/resume and graphics recovery on device.
7. Compare against production Android using matching local data and
   identical test conditions, then evaluate actual migration.

The Qt GUI thread and Android Java main/UI thread must not be assumed
identical; route each native or JNI callback to its correct owner.
The current 33ms polling timer and glFinish remain experimental. Avoid
claiming a battery improvement before measurements. Qt LGPL/GPL
distribution and inherited map resource licensing still require review
before release.

## Current acceptance boundary

Linux actual map software GL: passed, 52969031673.
Windows fixture link: passed, 52969031721; runtime untested.
Android fixture: audited APK, 52969031721; user reports 12/12 original physical checks passed, including horizontal marker movement on two-finger rotation. Actual map rotation remains untested.
Android real map: not compiled or run. This document records an audit,
not an implemented Android real-map bridge.

## First host implementation checkpoint

Extract the JNI-free Android path/task-loop setup into protected Platform::ConfigureAndroidHost in platform_android.cpp. The existing Android SDK calls it with its original Java GuiThread and the same raw path strings; settings initialization remains separate. The APK filename is not passed through the desktop trailing-slash setter. Introduce QtHostTaskLoop implementing the existing base::TaskLoop interface, using explicit queued Qt dispatch even for calls originating on the GUI thread. Reject new work after Close; pending callbacks are discarded, not executed during shutdown. The caller must stop and join producers before destroying the loop. Standalone host smoke exercises worker-to-Qt thread delivery, asynchronous same-thread posting, close/reject and pending callback cancellation. Qt host implementation is not yet wired to the real Android map executable. Existing Java platform retains its GUI queue. No JNI SDK link bypass, no claims of native map compile. The next gate is selection of the Qt-host platform implementation and its transitive native link dependencies.

## Native link gate implementation

`EXPLORESENSE_QUICK_ANDROID_LINK_PROBE=ON` selects an Android-only root configuration (SKIP_QT_GUI and SKIP_TESTS required). It omits the old SDK target and builds the real map, Drape, Qt frame source/MapItem and Qt host task-loop into a shared ELF using system GLESv3 rather than SDK GL3 pointer variables. The original Android configuration is unchanged when the option is off. The C++ worker JVM attach hooks are omitted only in this experimental configuration. `qt_android_offline_services.cpp` supplies explicit offline failure results for HTTP, downloads, sockets and secure storage and Qt locale values. Device power values use existing unknown sentinels. Localized map names are the desktop fallback, not full app translations. The probe has no entry point, host workspace or bundled assets: do not load or install it. Link with --no-undefined and --no-gc-sections; audit defined real map and adapter symbols and ARM64 ELF metadata. CI uses Qt 6.10.3 with production NDK r28c (28.2.13676358); this combination is experimental until the toolchain and full link pass. No APK is created by this workflow. Native link is separate from host bootstrap, resource packaging, Android GPU runtime and real-map acceptance.

## Resource provisioning and APK audit preparation

First native link run 52977767113 failed before CMake: configure.sh unconditionally generates categories.txt from data/categories-strings, which does not exist when JSON generation is skipped. The generated localization_dummy.cpp dependency libs/platform/localized_types_map.cpp is also absent in a clean checkout. Enable JSON, desktop UI and Serbian Latin generation, provision jq, verify generated files, retain provisioning log. World download and graphics generation remain skipped in the link-only gate. The native link has not yet run.

For the subsequent real-map APK, Android Platform::GetReader uses ZipFileReader directly over the APK's assets/ bytes. It cannot randomly read DEFLATE data, as the existing android/app/build.gradle.kts noCompress comment confirms. Added audit_assets.py with a manifest generated from an explicit already-staged asset directory. The minimum gate requires World.mwm, WorldCoasts.mwm, classificator.txt, countries.txt and categories.txt; every staged file must be nonempty, regular, free of symlinks, and present exactly once in the APK with ZIP_STORED, identical size and SHA256. The script never copies a user workspace. Run `python3 audit_assets.py manifest STAGED_ASSETS manifest.json` and `python3 audit_assets.py verify FINAL.apk manifest.json` in the future packaging job, before artifact publication; self-test is now part of the native link job. This is an audit primitive, not a completed asset staging list, complete renderer dependency proof or APK packaging implementation. Qt's own unrelated assets are not subject to the map manifest. No map binaries distributed in this commit.

## Actual Android map application packaging gate

Native link run 52985282074 passed (ARM64 real map and adapter symbols, no legacy Java host); asset self-test passed. Linux 52985281920 passed recovery: center restored (45,0), scale 3 to 2 on compact resize (exact scale continuity not established). Add optional real-map APK org.exploresense.quickmap, separate from both existing packages. On startup Qt's QAndroidApplication/QJniObject obtain only its own APK and cache paths; configure private ephemeral workspace and Qt GUI queue before Framework, read bundled worlds directly from APK, never fall back silently. Destroy GUI receiver after engine and Framework. Network denied and backups disabled, device services remain placeholders. Generate matching data, stage Android assets and selected runtime data, enforce ZIP_STORED and byte identity; audit permissions, signature, 16KiB ABI and actual packaged map marker plus unstripped engine symbols. The new job first retains the link-only gate, then reconfigures to package the real app. This is a first packaging attempt, not a successful runtime result. The debug APK may be significantly larger than the fixture. User must test real-map startup, rotation, pan/zoom, suspend, restoration and performance independently.

## Host/target Qt separation for resource preparation

Run 52991537189 repeated the ARM64 real native link successfully; package build was not reached. Host skin-generator configuration selected the installed ARM64 Qt6.10.3 target package while looking for desktop Qt6CoreTools (only system 6.4.2 found). Clearing several environment variables after install was insufficient. Move complete resource generation and staging before install-qt-action/Android SDK setup, select the system Linux Qt CMake prefix explicitly, retain resource logs and strict staged-asset audit. Add staging self-tests covering symlink dereference, duplicate equal bytes, conflicting files, outside/broken links, missing WorldCoasts and excluded extra MWM. Trigger the real-map job when the application CMake, entry point, Drape adapter, host header or APK audits change. No APK generated yet; no need for physical retest until the audited real-map artifact is published.

## First audited real-map Android APK — device acceptance pending (2026-12-31)

Source 4186d984f2b675cbbd01417b5540c850f45a7af9, run 53009554192, job 164135639647 passed native link, real-map app compilation, APK packaging and audits. Artifact 18349301799, exploresense-quickmap-arm64-ci, archive 113209545 bytes, expires 2027-01-14T17:57:13Z; contains ExploreSense-QuickMap-arm64.apk and SHA256SUMS. Download https://github.com/yurandrey/ExploreSense/actions/runs/53009554192/artifacts/18349301799 . Package org.exploresense.quickmap, SDK 28/36, v2 signature, no Android platform permissions (optional own signature-level receiver), backup disabled, 71 AArch64 ELF libraries with 16 KiB alignment, 324 ZIP_STORED assets byte-identical to staging (188917312 bytes), final real-map build marker verified. Linux real map and fixture 53009554059, Windows/Android fixture 53009554061 and repository 53009554086 passed. This is the first real-map Android APK, not verified runtime; original synthetic fixture 12/12 remains accepted. Request Pixel 9a device checks: offline startup with actual world/coasts and map label, pan, buttons and pinch zoom, actual rotation, recreate source, background/resume, screen lock/unlock, orientation where permitted, Cyrillic input with keyboard and map recovery, repeated gestures/performance and clean relaunch. World-only detail and no GNSS or networking expected; no test of future globe renderer or production features. If crash/blank map, request screenshot and adb logcat if available. Do not remove legacy renderer or claim full device acceptance. User confirmed OSM nonblocking credit dismissal after five seconds of actual visibility or first map interaction, whichever comes first; this remains a future UI requirement, not implemented by this APK. Continue core-first work after this bounded experiment, minimal transitional Drape integration.

## Pixel 9a actual map runtime — 2026-12-31

User completed all 14 physical checks on APK source 4186d984 (run 53009554192, artifact 18349301799): offline launch, real worlds, pan/zoom, actual two-finger and button rotation, source recreation, suspend/resume, lock/unlock, orientation, IME and relaunch. Functional feasibility established, not defect-free acceptance: finger drag inverted in both axes, rotation glyph absent, cumulative GPU copies rise about 100 after gestures/recreation and 300 on first startup, occasional lag after repeated foreground transitions/recreation. Screenshot shows OpenGL ES 3.2. Cumulative frame copies do not measure retained allocations; root cause of lag unproven. Fix adapter Scroll sign (do not change legacy Drape behavior), draw rotation button icon without font glyph dependency, stop polling during suspension and prevent queued scene updates restarting hidden source. Linux smoke now requires signed viewport displacement for right/down drag, not just changed pixels. No change to synchronization/fence ownership or full renderer optimization; physical retest needed only for affected behavior when rebuilt. Core-first plan remains; no removal of legacy renderer. No final performance/power/memory qualification.

## Corrected prototype build and distinct coastal recovery fixture

Source dca451be: Android real-map run 53015945209 passed compilation, packaging and APK audit; artifact 18352341059 (113212509 bytes archive). Repository 53015945189, Linux fixture and Windows/Android fixture 53015945367 passed. Linux actual-map run 53015945252 verified signed drag (0,0) -> (-27,25.5789), then failed nonuniform-pixel recovery assertion at compact size centered over Atlantic; starts, frame copies, worlds, center and scale passed, visual correctness not established. Separate direction test from recovery target by panning back to known previously passing (45,0) coastal scene and requiring nonuniform pre-recovery capture and target coordinates; retain original strict post-recreation criterion and deadline. No assumption that ocean alone proves failure cause. Also use button palette text color for Canvas glyph (prior hardcoded dark color could lack contrast on dark Android buttons). No production renderer change; focused physical recheck still pending.

## Repeated Android source recreation: blank scene report

User video 11554.mp4 and clarification: repeated manual Recreate source presses (touch indicators not recorded), similar issue on app resume. Frames show intermittent dark map, partial UI labels missing, some successful restores, GPU copies advancing and producer starts increasing to 10. This is a reproducible visual defect, not just performance/counter concern. Root cause unproven. Linux/fixture/cross checks on 552d0ba passed (53020021742, 53020021652); physical Android result still blocks robust lifecycle acceptance. Targeted adapter changes: explicit scene-node/native texture destruction ordering (wrapper before its backing FBO), common Qt Quick GL state reset after native operations, consumer context identity guard, retain last successfully copied same-size frame during producer restart, do not count GL-error blits as successful, bounded diagnostics. No CPU readback added, no changes to production Drape, and no claim this resolves the device defect until retested. Trigger real-map builds for adapter/QML/Qt context changes. If still reproducible, collect local logcat and consider suspending this temporary adapter experiment in favor of core-first work; do not remove production renderer. Debug APKs use different signing keys; uninstall only previous isolated quickmap before reinstall if signature conflict.

## Hardened adapter build — focused device recheck pending

63f3d88 Android 53022117088 passed package and audits; artifact 18353673815 (archive 113217531 bytes, expires 2027-01-14T19:28:40Z). Linux real/fixture 53022116965 passed; recovery 970 ms with retained center (45,0), scale 3 to 2. New diagnostics show repeated setup GL_INVALID_VALUE (1281) with complete read/draw FBOs before successful recovery; cause not isolated, not proof of Android fix. Cross 53022117082 and repository 53022117037 passed. Request only focused repeated recreation and resume checks. Continue core work independently, no production renderer retirement.

## Android lifecycle defect persists — isolate diagnostic rendering

User's focused check of 63f3d88 reports freeze during refresh and missing zoom glyphs; screenshots show actual map retained, Canvas rotation visible, Qt text controls absent, status Suspended/awaiting map after resume (253 copies, 4 starts). Previous GPU adapter not accepted as stable; root cause unconfirmed. For real-map prototype only, use independent GUI-owned offscreen GL root (never share with Qt Quick), Drape still uses its own shared worker contexts. At most 10 polls/s and 1280px per axis, read completed RGBA frame via private FBO, vertical correction, Qt-owned QImage texture upload; no raw GL operations in Qt Quick render callback for real map. Keep last frame through source recreation; foreground inactive/active restarts timer, scene graph resource release does not destroy independent producer. Preserve original synthetic GPU fixture for capability tests. Diagnostic CPU overhead intentional, not candidate final renderer performance. Physical verification pending; no claim of root-cause repair. If still defective, freeze this prototype and continue core-first; do not endlessly tune obsolete Drape integration. Core 53026381696 all three jobs passed.

## Diagnostic prototype device acceptance — 2026-12-31

Source 89cdd537, actual Android map run 53027912891, artifact 18355259664, Linux real/fixture 53027912872, cross-platform 53027912911 and repository 53027912905 all passed. Linux isolated real-map recovery 980 ms with center and scale retained, no reported GPU-copy errors in this run. User confirms all works on Pixel 9a in focused recheck. User reports slow initial map formation and similarly slow rebuilding on resume, slower than earlier prototypes which were also insufficient for release. Accept bounded diagnostic host feasibility and focused functional recheck; not release renderer performance or full hardware parity. Freeze unnecessary experimental Drape optimization, preserve this diagnostic path; CPU readback 10Hz/1280px is not a production architecture. Record performance requirements in EXPLORESENSE_3D_GLOBE_PLAN.md. No new APK requested; resume core-first development.
