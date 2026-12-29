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
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -d "$work/classes" "$src/TerrainGrid.java" "$src/TerrainTileKey.java" "$src/HgtTileReader.java" "$src/HgtTerrainSource.java" "$src/TerrainStore.java" "$src/TerrainRegion.java" "$src/TerrainGeometry.java" "$src/TerrainSurface.java" "$src/TerrainProfile.java" "$src/TerrainDerivatives.java" "$src/TerrainContours.java" "$src/TerrainRaster.java" "$src/TerrainContourLines.java" "$src/TerrainVisibility.java" "$src/TerrainViewshed.java" "$src/TerrainHorizon.java" "$src/TerrainSunEvents.java" "$src/CopernicusDged.java" "$src/CopernicusTerrainSource.java" "$src/CopernicusStore.java" "$src/TerrainCoverage.java" "$src/TerrainCatalog.java" "$src/TerrainDownload.java" "android/sdk/src/main/java/app/organicmaps/sdk/measurements/Astronomy.java"
cp="$work/classes:$JUNIT_JAR:$HAMCREST_JAR"
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" -d "$work/classes" "$testsrc/TerrainGridTest.java" "$testsrc/HgtTerrainSourceTest.java" "$testsrc/TerrainStoreTest.java" "$testsrc/TerrainRegionTest.java" "$testsrc/TerrainProfileTest.java" "$testsrc/TerrainDerivativesTest.java" "$testsrc/TerrainContoursTest.java" "$testsrc/TerrainRasterTest.java" "$testsrc/TerrainContourLinesTest.java" "$testsrc/TerrainVisibilityTest.java" "$testsrc/TerrainViewshedTest.java" "$testsrc/TerrainHorizonTest.java" "$testsrc/CopernicusDgedTest.java" "$testsrc/CopernicusStoreTest.java" "$testsrc/CopernicusCompressedTest.java" "$testsrc/CopernicusCogSourceTest.java" "$testsrc/CopernicusNativeGeometryTest.java" "$testsrc/TerrainCatalogTest.java" "$testsrc/TerrainDownloadTest.java"
printf 'Terrain core at %s\n' "$(git rev-parse HEAD)"
java -cp "$cp" org.junit.runner.JUnitCore app.organicmaps.terrain.TerrainGridTest app.organicmaps.terrain.HgtTerrainSourceTest app.organicmaps.terrain.TerrainStoreTest app.organicmaps.terrain.TerrainRegionTest app.organicmaps.terrain.TerrainProfileTest app.organicmaps.terrain.TerrainDerivativesTest app.organicmaps.terrain.TerrainContoursTest app.organicmaps.terrain.TerrainRasterTest app.organicmaps.terrain.TerrainContourLinesTest app.organicmaps.terrain.TerrainVisibilityTest app.organicmaps.terrain.TerrainViewshedTest app.organicmaps.terrain.TerrainHorizonTest app.organicmaps.terrain.CopernicusDgedTest app.organicmaps.terrain.CopernicusStoreTest app.organicmaps.terrain.CopernicusCompressedTest app.organicmaps.terrain.CopernicusCogSourceTest app.organicmaps.terrain.CopernicusNativeGeometryTest app.organicmaps.terrain.TerrainCatalogTest app.organicmaps.terrain.TerrainDownloadTest
