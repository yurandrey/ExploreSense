# ExploreSense — isolated Qt Quick prototype

Status: experimental, not a replacement of the Android or Qt Widgets GUI.
The owner approved Qt 6 / QML / C++23 on 2026-12-31. Keep the three existing
Core/Platform/Sensor API boundaries; add a common UI command/state facade
rather than moving domain logic into QML.

## Standalone graphics/UX experiment (no map engine required)

Requires Qt 6.4+ Core, Gui, Qml, Quick, QuickControls2, OpenGL, CMake and a
C++23 compiler. Qt Quick runtime QML modules must be installed as well.
Build on Linux or Windows in a Qt-enabled developer shell:

    cmake -S qt/quick_prototype -B build/quick -DCMAKE_BUILD_TYPE=Release
    cmake --build build/quick --config Release

Run exploresense_quick_prototype (on multi-config generators under Release).
The default source is an explicitly labelled GPU test fixture, not real map.
Four asymmetric quadrants test vertical orientation, a marker responds to
input. The same QML components reflow at 760 logical pixels, and include
mouse/wheel/pinch/rotation controls and Cyrillic text entry.

Desktop smoke mode (--smoke) checks the actual composed pixels in wide and
compact windows, and verifies that frames continue after resize. Only smoke
mode does a diagnostic grabWindow readback. The normal path creates a second
sharing OpenGL context, produces a texture, performs one GPU-only blit into a
consumer-owned FBO and wraps it using QSGOpenGLTexture::fromNative. No per-frame
CPU image, Qt Widgets or QQuickFramebufferObject. The basic render loop and
glFinish are deliberate conservative experiment choices, not a performance
claim or final API commitment. Actual context loss / suspend / GPU profiling
requires device testing.

## Real Drape (desktop opt-in)

The repository root has EXPLORESENSE_QUICK_DRAPE_PROTOTYPE=ON. The build
script may keep SKIP_QT_GUI=ON: this experimental target does not build the
old Widgets frontend. Example from repository root:

    CMAKE_CONFIG="-DEXPLORESENSE_QUICK_DRAPE_PROTOTYPE=ON" \
      tools/unix/build_omim.sh -d -n 2 -p /tmp/es-quick exploresense_quick_prototype

Run the binary with --drape /absolute/path/to/complete/data. Supply real local
map and renderer resources (including generated styles/symbols and MWM
files); the prototype does not acquire maps. It uses a temporary writable
and settings directory, not an existing user workspace. First real-engine
runtime test must be isolated/offline because inherited desktop services
have not undergone the production privacy audit. No network/download UI.
The native adapter reuses existing Drape Qt context factory and adds a
synchronized frame visitor. It pins source until GPU copy completes even
during resize. The consumer owns the imported destination texture.
Map commands use the real Framework. Full real-map run, physical gestures
and context recovery are NOT certified by the compile gate.

## Gates before migration

1. Linux fixture and real Drape compile/link, actual map with offline data.
2. Same standalone QML fixture on Windows and Android; actual Drape adapters
   and packaging for both. Windows inherits legacy portability gaps.
3. Verify actual map gestures, overlays, typography/IME, DPI, lifecycle and
   GPU synchronization; benchmark memory, frame pacing and energy on Pixel 9a.
4. Audit license/deployment, all network services and system API adapters.
5. Only then migrate production UI incrementally with feature parity.
Do not delete or replace existing screens yet.

## Cross-platform fixture gate (second experiment)

Windows x64 MSVC and Android arm64 use pinned Qt 6.10.3, not a production dependency decision. The Android job uses Qt's matching NDK r27c, SDK 36 and JDK 17. Standalone fixture only; separate package org.exploresense.quickprototype; generated SDK manifest without automatic permissions. Final package audit requires no requested permissions, correct ID, arm64 native libraries and 16 KiB ELF/ZIP alignment. No release or actual navigation functionality. Check the CI logs; a compiled or packaged fixture is not device acceptance. The same QML displays graphics backend, frame count and producer start count. Explicit producer recreation is included in Linux smoke, and can be triggered by a button on device. Actual Android app suspend/resume and GPU context loss remain distinct tests. The fixture never reads user data or downloads maps.

## Real map automated runtime qualification

The Linux real-Drape CI job now also prepares the resources for the repository's exact map series/version using configure.sh, records the World and WorldCoasts SHA256 values (diagnostic, not a publisher signature), and runs the actual adapter inside a network namespace with no uplink and temporary settings. --drape-smoke --capture-dir DIR checks both MWM registrations, composed nonuniform central map pixels, zoom scale and pixel change, pan center and pixel change, and producer recreation with compact resize. PNG captures and logs are retained for review. This is a software GL smoke test, not device, hardware GPU, full gesture or energy qualification. Resource provisioning or runtime failures are reported separately from successful link. No application network access allowed in the test.

## Idle-copy suppression experiment

Producer sequence travels with a completed frame and its actual published extent. The consumer-owned node keeps the source start number and last successful sequence; unchanged pixels need no additional GPU blit or glFinish. A resize allocating a new target or a producer restart forces a new copy. The fixture also avoids redrawing static pixels. The 33 ms polling timer is still present; this is not event-driven scheduling or a measured power improvement. The diagnostic counter now counts actual GPU copies, and the smoke test explicitly verifies a stable idle count followed by a new copy after input. The Android packaging gate selects the specific final Gradle APK rather than searching for a unique APK throughout the entire build tree.

## First real-map startup repair

The first offline runtime runs loaded World and WorldCoasts (261105) but hit GetCurrentZoom before initial UpdateScene. Resolve initial zoom from the actual model view before any terrain viewport publication/rendering and request the first scene update; initialize viewport size on first frame. Quick's offscreen context receives the initial size and allocates its FBO before the initial empty frame; existing Widgets API retains default parameter. No assertion disabled. Android APK builds succeeded; audit now recognizes aapt SDK fields without whitespace and permits only the optional package-private AndroidX receiver permission after verifying its signature protection and declaration in the actual merged XML. All platform permissions, including INTERNET, remain forbidden. No real map display or device success claimed until new checks pass.

## Physical fixture rotation diagnostic

Pixel 9a user report: 11/12 passed, two-finger rotation unconfirmed. Original marker translated horizontally for rotate, so the test was ambiguous. The replacement GPU arrow has a magenta tip and rotates about its center; QML shows angle and number of rotation commands. Linux smoke verifies the actual magenta tip moves from north to east on a 90-degree command. That checks producer output, not physical touch gesture recognition. A05 remains open until device retest. Production GUI unchanged.

## Real-map recreation regression diagnostics

Run 52976046803 passed compile, map load, zoom and pan but failed the compound compact-recreation assertion. Earlier real-map runs passed. The adapter no longer unconditionally ShowAll() after Framework::CreateDrapeEngine loads the saved viewport, and retains its accumulated commanded angle. Recreate before compact resize so the prior camera can be saved. Recovery now polls with a bounded 25-second deadline, requires all former conditions and compact dimensions, captures the final image even if another condition is false, and logs old/new center, scale, source starts, copies, maps and image diversity. This is a candidate repair, not a verified fix; actual camera continuity is logged but not yet independently asserted.
