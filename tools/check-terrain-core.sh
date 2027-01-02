#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
: "${JUNIT_JAR:?Set JUNIT_JAR to JUnit 4.13.2}"
: "${HAMCREST_JAR:?Set HAMCREST_JAR to Hamcrest Core 1.3}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/empty-source"
src=android/app/src/main/java/app/organicmaps/terrain
testsrc=android/app/src/test/java/app/organicmaps/terrain
sdk=android/sdk/src/main/java/app/organicmaps/sdk
sdktest=android/sdk/src/test/java/app/organicmaps/sdk
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -d "$work/classes" "$src/TerrainGrid.java" "$src/TerrainTileKey.java" "$src/HgtTileReader.java" "$src/HgtTerrainSource.java" "$src/TerrainStore.java" "$src/TerrainRegion.java" "$src/TerrainGeometry.java" "$src/TerrainSurface.java" "$sdk/terrain/NativeTerrain.java" "$sdk/measurements/NativeAutomaticAltitudeReference.java" "$sdk/measurements/AutomaticAltitudeReference.java" "$sdk/measurements/AltitudeReferenceFilter.java" "$sdk/measurements/InstrumentMath.java" "$src/NativeCopernicusSurface.java" "$src/NativeGeoidCache.java" "$src/TerrainProfile.java" "$sdk/measurements/ProfileDisplayScale.java" "$src/TerrainDerivatives.java" "$src/TerrainContours.java" "$src/TerrainRaster.java" "$src/TerrainContourLines.java" "$src/TerrainVisibility.java" "$src/TerrainViewshed.java" "$src/TerrainHorizon.java" "$src/TerrainSunEvents.java" "$src/CopernicusDged.java" "$src/CopernicusTerrainSource.java" "$src/CopernicusStore.java" "$src/TerrainCoverage.java" "$src/TerrainCatalog.java" "$src/TerrainDownload.java" "$src/TerrainMapRegion.java" "$src/ArchiveRegionSelection.java" "$src/TerrainHeightCodec.java" "$src/TerrainBlockFile.java" "$src/Egm2008Grid.java" "$src/Egm2008Resource.java" "$src/GeoidDownloadPolicy.java" "$src/HeightReference.java" "$src/Egm2008Fix.java" "$src/TerrainObserverTools.java" "$src/SolarEventDirections.java" "$src/RouteTerrainProfile.java" "$src/RouteTerrainDownload.java" "$src/RouteTerrainCorridor.java" "$src/MwmRouteProfile.java" "$sdk/measurements/Measurement.java" "$sdk/location/TrackMeasurements.java" "$sdk/location/TrackMeasurementGraph.java" "$sdk/location/TrackSamplingPolicy.java" "android/sdk/src/main/java/app/organicmaps/sdk/measurements/RouteElevation.java" "android/sdk/src/main/java/app/organicmaps/sdk/measurements/Astronomy.java"
cp="$work/classes:$JUNIT_JAR:$HAMCREST_JAR"
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" -d "$work/classes" "$testsrc/TerrainGridTest.java" "tools/tests/java/app/organicmaps/terrain/NativeTerrainBridgeTest.java" "$testsrc/HgtTerrainSourceTest.java" "$testsrc/TerrainStoreTest.java" "$testsrc/TerrainRegionTest.java" "$testsrc/TerrainProfileTest.java" "$sdktest/measurements/ProfileDisplayScaleTest.java" "$testsrc/TerrainDerivativesTest.java" "$testsrc/TerrainContoursTest.java" "$testsrc/TerrainRasterTest.java" "$testsrc/TerrainContourLinesTest.java" "$testsrc/TerrainVisibilityTest.java" "$testsrc/TerrainViewshedTest.java" "$testsrc/TerrainHorizonTest.java" "$testsrc/CopernicusDgedTest.java" "$testsrc/CopernicusStoreTest.java" "$testsrc/CopernicusCompressedTest.java" "android/app/src/sharedTest/java/app/organicmaps/terrain/CopernicusTiffFixture.java" "android/app/src/sharedTest/java/app/organicmaps/terrain/GeoidFixture.java" "$testsrc/CopernicusCogSourceTest.java" "$testsrc/CopernicusNativeGeometryTest.java" "$testsrc/TerrainCatalogTest.java" "$testsrc/TerrainDownloadTest.java" "$testsrc/TerrainMapRegionTest.java" "$testsrc/ArchiveRegionSelectionTest.java" "$testsrc/TerrainBlockFileTest.java" "$testsrc/CopernicusBlockStoreTest.java" "$testsrc/Egm2008GridTest.java" "$testsrc/GeoidDownloadPolicyTest.java" "$testsrc/HeightReferenceTest.java" "$testsrc/Egm2008FixTest.java" "$testsrc/TerrainObserverToolsTest.java" "$testsrc/SolarEventDirectionsTest.java" "$testsrc/RouteTerrainProfileTest.java" "$testsrc/RouteTerrainDownloadTest.java" "$testsrc/RouteTerrainCorridorTest.java" "$testsrc/MwmRouteProfileTest.java" "$sdktest/location/TrackMeasurementsTest.java" "$sdktest/location/TrackMeasurementGraphTest.java" "$sdktest/location/TrackSamplingPolicyTest.java"
printf 'Terrain core at %s\n' "$(git rev-parse HEAD)"

# Verify actual JNI symbols, exception and handle boundaries on a host JVM.
# No Android SDK, APK, or Android Check is involved.
: "${JAVA_HOME:?Set JAVA_HOME to the host JDK}"
"${CXX:-c++}" -std=c++23 -O2 -Wall -Wextra -Wpedantic -Werror -fno-fast-math -fPIC -shared -pthread \
  -Ilibs -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  libs/terrain/terrain_geometry.cpp \
  libs/terrain/terrain_grid.cpp \
  libs/terrain/terrain_surface.cpp \
  libs/terrain/terrain_derivatives.cpp \
  libs/terrain/terrain_profile.cpp \
  libs/terrain/terrain_raster.cpp \
  libs/terrain/terrain_visibility.cpp \
  libs/terrain/terrain_astronomy.cpp \
  libs/terrain/terrain_map_tiles.cpp \
  libs/terrain/terrain_contours.cpp \
  libs/terrain/terrain_contour_lines.cpp \
  libs/terrain/terrain_map_contours.cpp \
  libs/terrain/terrain_height_codec.cpp \
  libs/terrain/terrain_height_block.cpp \
  libs/terrain/terrain_block_file.cpp \
  libs/terrain/terrain_block_cache.cpp \
  libs/terrain/terrain_copernicus_record.cpp \
  libs/terrain/terrain_copernicus_catalog.cpp \
  libs/terrain/terrain_copernicus_surface.cpp \
  libs/terrain/terrain_copernicus_import.cpp \
  libs/terrain/terrain_geoid.cpp \
  libs/terrain/terrain_sha256.cpp \
  libs/portable_hash/sha256.cpp \
  libs/exploresense_platform/file_terrain.cpp \
  libs/exploresense_platform/file_terrain_cache.cpp \
  libs/exploresense_api/reference_network.cpp \
  libs/instruments/instrument_math.cpp \
  android/sdk/src/main/cpp/app/organicmaps/sdk/measurements/NativeAutomaticAltitudeReference.cpp \
  android/sdk/src/main/cpp/app/organicmaps/sdk/terrain/NativeTerrain.cpp \
  -lz -o "$work/liborganicmaps.so"
java -Xcheck:jni -Djava.library.path="$work" -cp "$cp" org.junit.runner.JUnitCore app.organicmaps.terrain.TerrainGridTest app.organicmaps.terrain.HgtTerrainSourceTest app.organicmaps.terrain.TerrainStoreTest app.organicmaps.terrain.TerrainRegionTest app.organicmaps.terrain.TerrainProfileTest app.organicmaps.sdk.measurements.ProfileDisplayScaleTest app.organicmaps.terrain.TerrainDerivativesTest app.organicmaps.terrain.TerrainContoursTest app.organicmaps.terrain.TerrainRasterTest app.organicmaps.terrain.TerrainContourLinesTest app.organicmaps.terrain.TerrainVisibilityTest app.organicmaps.terrain.TerrainViewshedTest app.organicmaps.terrain.TerrainHorizonTest app.organicmaps.terrain.CopernicusDgedTest app.organicmaps.terrain.CopernicusStoreTest app.organicmaps.terrain.CopernicusCompressedTest app.organicmaps.terrain.CopernicusCogSourceTest app.organicmaps.terrain.CopernicusNativeGeometryTest app.organicmaps.terrain.TerrainCatalogTest app.organicmaps.terrain.TerrainDownloadTest app.organicmaps.terrain.TerrainMapRegionTest app.organicmaps.terrain.ArchiveRegionSelectionTest app.organicmaps.terrain.TerrainBlockFileTest app.organicmaps.terrain.CopernicusBlockStoreTest app.organicmaps.terrain.Egm2008GridTest app.organicmaps.terrain.GeoidDownloadPolicyTest app.organicmaps.terrain.HeightReferenceTest app.organicmaps.terrain.Egm2008FixTest app.organicmaps.terrain.TerrainObserverToolsTest app.organicmaps.terrain.SolarEventDirectionsTest app.organicmaps.terrain.RouteTerrainProfileTest app.organicmaps.terrain.RouteTerrainDownloadTest app.organicmaps.terrain.RouteTerrainCorridorTest app.organicmaps.terrain.MwmRouteProfileTest app.organicmaps.sdk.location.TrackMeasurementsTest app.organicmaps.sdk.location.TrackMeasurementGraphTest app.organicmaps.sdk.location.TrackSamplingPolicyTest
java -Xcheck:jni -Djava.library.path="$work" -cp "$cp" org.junit.runner.JUnitCore app.organicmaps.terrain.NativeTerrainBridgeTest

# Optional provider qualification, never run in the ordinary offline core check.
if [[ -n "${EXPLORESENSE_PROVIDER_CHECK:-}" ]]; then
  javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" \
    -d "$work/classes" tools/tests/provider/app/organicmaps/terrain/RealProviderCheck.java
  java -Xcheck:jni -Djava.library.path="$work" -cp "$cp" \
    app.organicmaps.terrain.RealProviderCheck "$EXPLORESENSE_PROVIDER_CHECK" "$work/provider"
fi
