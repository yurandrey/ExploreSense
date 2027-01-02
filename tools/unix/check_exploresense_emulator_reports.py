#!/usr/bin/env python3
"""Fail closed if connected Android tests were not actually executed."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("android/app/build/outputs/androidTest-results/connected")
expected = {
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "javaStoredTileNativeReadAndLease"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "viewshedProjectionBridgeWithoutDemHandles"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "productionRouteUsesNativeSurfaceAndKeepsCatalogClean"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "geoidAndHandleCapacity"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "nativePressureReferenceSession"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "mapRasterUsesNativeProjectedPixelCenters"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "selectedPointSlopeUsesNativeDerivatives"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "livePhoneHeadingSlopeRejectsStaleAndMagneticSamples"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "previewRasterTimingBaseline"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "cachedRasterParityInvalidationAndTiming"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "nativeContourViewportAndCancellation"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "rasterLegendMatchesNativePalette"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "officialDemPairFallsBackWithProvenance"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "productionDownloadUsesNativeImportAndCancellation"),
    ("app.organicmaps.terrain.NativeTerrainBridgeTest", "nativeGeoidCachePreservesDatumAndInvalidates"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "privateGeoidService"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "archiveDocumentPreviewAndVerification"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "archiveDocumentDemImport"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "archiveDocumentDemBatchImport"),
    ("app.organicmaps.terrain.AndroidMapArchiveTaskTest", "ownerLeaseAndRejectedDocumentTask"),
    ("app.organicmaps.terrain.AndroidMapArchiveTaskTest", "realMapDocumentImport"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "bundledGeoidService"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "privateRasterCacheSettings"),
    ("app.organicmaps.terrain.AndroidTerrainIntegrationTest", "privateImportSelectionAndNativeRoute"),
}
seen = set()
passed = set()
issues = []
reports = sorted(root.rglob("TEST-*.xml"))
if not reports:
    raise SystemExit("No Android instrumentation XML results")
for path in reports:
    try:
        cases = list(ET.parse(path).iter("testcase"))
    except (ET.ParseError, OSError) as exc:
        issues.append(f"Unreadable Android report: {path}: {exc}")
        continue
    if not cases:
        issues.append(f"Zero Android tests executed: {path}; inspect emulator logcat")
    for case in cases:
        key = (case.get("classname"), case.get("name"))
        failed = False
        for tag in ("failure", "error", "skipped"):
            for detail in case.findall(tag):
                failed = True
                issues.append(f"Android test {tag}: {key}")
                # Keep the actual assertion/stack trace visible even when
                # the report ZIP cannot be opened. Bound console output.
                print(f"{tag}: {key}: {detail.get('message', '')[:1000]}")
                print((detail.text or "")[:4000])
        if key in expected:
            if key in seen:
                issues.append(f"Duplicate expected Android test: {key}")
            seen.add(key)
            if not failed:
                passed.add(key)
missing = expected - seen
if missing:
    issues.append(f"Missing Android tests: {sorted(missing)}")
print(f"Passed {len(passed)} of {len(expected)} required Android tests in {len(reports)} report(s)")
if issues:
    for issue in issues:
        print(issue, file=sys.stderr)
    raise SystemExit(1)
print(f"Verified {len(seen)} required real Android instrumentation tests in {len(reports)} report(s)")
