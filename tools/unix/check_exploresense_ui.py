#!/usr/bin/env python3
"""Source-level regressions for the V0.2 chart crash and clipped portrait row."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2] / "android/app/src/main/res"
A = "{http://schemas.android.com/apk/res/android}"
chart = ET.parse(ROOT / "layout/preference_diagnostic_chart.xml").getroot()
assert chart.get(A + "id") != "@+id/es_diagnostic_chart", "AndroidX can replace item root ID"
assert len([v for v in chart if v.get(A + "id") == "@+id/es_diagnostic_chart"
            and v.tag == "FrameLayout"]) == 1, "Missing dedicated chart container"
for name, cls in (("prefs_live_instruments.xml", "InstrumentDisplayPreference"),
                  ("prefs_measurement_diagnostics.xml", "DiagnosticChartPreference")):
    root = ET.parse(ROOT / "xml" / name).getroot()
    pref = root.find("app.organicmaps.settings." + cls)
    assert pref is not None and pref.get(A + "layout") == "@layout/preference_diagnostic_chart"
row = ET.parse(ROOT / "layout/map_buttons_bottom.xml").getroot().find("LinearLayout")
assert row is not None and row.get(A + "layout_width") == "match_parent"
assert row.get("style") is None and row.get(A + "maxWidth") is None
assert row.get(A + "orientation") == "horizontal"
expected = ["left_button", "btn_search", "btn_weather", "btn_instruments",
            "btn_route_planner", "btn_bookmarks", "menu_button", "my_position"]
assert [v.get(A + "id") for v in row.findall("include")] == ["@+id/" + x for x in expected]
land = ET.parse(ROOT / "layout-land/map_buttons_bottom.xml").getroot()
assert [v.get(A + "id") for v in land.findall("include")] == ["@+id/" + x for x in expected]
position = ET.parse(ROOT / "layout/map_buttons_myposition.xml").getroot()
assert position.get("style") == "@style/MwmWidget.M3.FAB.MapButton.Square"
assert position.get("{http://schemas.android.com/apk/res-auto}shapeAppearanceOverlay") == "@style/MwmWidget.M3.FAB.MapButton.Square"
# Android versions before API 26 restrict log tags to 23 characters.
import re
for cls in ("DiagnosticChartPreference", "InstrumentDisplayPreference"):
    source = (ROOT.parent / "java/app/organicmaps/settings" / (cls + ".java")).read_text(encoding="utf-8")
    for tag in re.findall(r'android\.util\.Log\.[vdiew]\("([^"]+)"', source):
        assert len(tag) <= 23, f"Overlong log tag: {tag}"
print("ExploreSense UI source checks passed")
