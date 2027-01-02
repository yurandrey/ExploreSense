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
reports = sorted(root.rglob("TEST-*.xml"))
if not reports:
    raise SystemExit("No Android instrumentation XML results")
for path in reports:
    cases = list(ET.parse(path).iter("testcase"))
    if not cases:
        raise SystemExit(f"Zero Android tests executed: {path}; inspect emulator logcat")
    for case in cases:
        key = (case.get("classname"), case.get("name"))
        if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
            raise SystemExit(f"Failed/skipped Android test: {key}")
        if key in expected:
            if key in seen:
                raise SystemExit(f"Duplicate expected Android test: {key}")
            seen.add(key)
missing = expected - seen
if missing:
    raise SystemExit(f"Missing Android tests: {sorted(missing)}")
print(f"Verified {len(seen)} required real Android instrumentation tests in {len(reports)} report(s)")
