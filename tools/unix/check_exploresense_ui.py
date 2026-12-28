#!/usr/bin/env python3
"""Verify UI reachability and preservation of settings during the redesign."""
from collections import Counter
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

REPO = Path(__file__).resolve().parents[2]
ROOT = REPO / "android/app/src/main/res"
JAVA = ROOT.parent / "java/app/organicmaps"
A = "{http://schemas.android.com/apk/res/android}"
APP = "{http://schemas.android.com/apk/res-auto}"

def xml(path):
    return ET.parse(ROOT / path).getroot()

def java(path):
    return (JAVA / path).read_text(encoding="utf-8")

def ids(root):
    return Counter(v.get(A + "id").replace("@+id/", "").replace("@id/", "")
                   for v in root.iter() if v.get(A + "id"))

# Existing chart and map target regressions.
chart = xml("layout/preference_diagnostic_chart.xml")
assert chart.get(A + "id") != "@+id/es_diagnostic_chart", "AndroidX can replace item root ID"
assert len([v for v in chart if v.get(A + "id") == "@+id/es_diagnostic_chart"
            and v.tag == "FrameLayout"]) == 1, "Missing dedicated chart container"
for name, cls in (("prefs_live_instruments.xml", "InstrumentDisplayPreference"),
                  ("prefs_measurement_diagnostics.xml", "DiagnosticChartPreference")):
    root = xml("xml/" + name)
    pref = root.find(".//app.organicmaps.settings." + cls)
    assert pref is not None and pref.get(A + "layout") == "@layout/preference_diagnostic_chart"

expected = ["left_button", "btn_search", "btn_route_planner",
            "btn_bookmarks", "menu_button", "my_position"]
for name in ("layout/map_buttons_bottom.xml", "layout-land/map_buttons_bottom.xml"):
    row = xml(name).find("LinearLayout")
    assert row is not None and row.get(A + "layout_width") == "match_parent", name
    assert row.get("style") is None and row.get(A + "maxWidth") is None, name
    assert row.get(A + "orientation") == "horizontal", name
    assert [v.get(A + "id") for v in row.findall("include")] == ["@+id/" + x for x in expected], name
position = xml("layout/map_buttons_myposition.xml")
assert position.get("style") == "@style/MwmWidget.M3.FAB.MapButton.Square"
assert position.get(APP + "shapeAppearanceOverlay") == "@style/MwmWidget.M3.FAB.MapButton.Square"

# The old eight-button row was reduced, not its features. Check the actual
# actions in the regular map menu, and the unchanged map controller handlers.
activity = java("MwmActivity.java")
menu = activity.split("public ArrayList<MenuBottomSheetItem> getMenuBottomSheetItems", 1)[1]
menu = menu.split("return items;", 1)[0]
for callback in ("MapButtonsController.MapButtons.instruments",
                 "MapButtonsController.MapButtons.weather", "AstronomyActivity.class",
                 "NotesActivity.class", "this::onDownloadMapsOptionSelected",
                 "this::onTrackRecordingOptionSelected", "this::scanQrCode",
                 "this::onShareLocationOptionSelected", "this::lockMapTouches",
                 "this::onSettingsOptionSelected"):
    assert callback in menu, f"Map menu lost {callback}"
for action in ("case instruments ->", "case weather ->", "case routePlanner ->",
               "case bookmarks ->", "case myPosition ->", "case toggleMapLayer ->"):
    assert action in activity, f"Map handler lost {action}"
controller = java("maplayer/MapButtonsController.java")
assert "findViewById(R.id.es_map_bottom_row)" in controller
assert "lockMapTouches()" in controller
assert all(controller.count("R.id." + name) > 0 for name in expected)
assert all(ids(xml("layout/routing_plan.xml"))[name] == 1 for name in (
    "es_route_center_point", "es_route_edit_waypoints", "es_route_analysis",
    "es_route_calculate", "es_route_mixed", "es_route_saved_mixed", "route_type",
    "vehicle", "pedestrian", "bicycle", "ruler", "transit", "routing_options_btn"))
layer = xml("layout/item_layer.xml")
assert all(ids(layer)[name] == 1 for name in ("btn", "name", "marker", "es_layer_toggle"))
assert "LinearLayoutManager.VERTICAL" in java("maplayer/ToggleMapLayerFragment.java")
assert "item.getMode().isEnabled(context)" in java("maplayer/LayersAdapter.java")
assert all("availableLayers.add(Mode." + m + ")" in java("maplayer/LayersUtils.java")
           for m in ("OUTDOORS", "ISOLINES", "SUBWAY"))
for name, expected_ids in (
        ("item_bookmark_category.xml", ("checkbox", "name", "size", "drag_handle", "more")),
        ("item_bookmark_button.xml", ("image", "text")),
        ("item_bookmark_group_list_header.xml", ("text_message", "button"))):
    assert all(ids(xml("layout/" + name))[i] == 1 for i in expected_ids), name

# Functional preference attributes and types are frozen to the source before
# the redesign. Display title, summary and icon may be changed deliberately.
snapshot = json.loads((REPO / "tools/unix/exploresense_ui_preferences.json").read_text(encoding="utf-8"))
cosmetic = {A + "title", A + "summary", A + "icon", APP + "icon", APP + "singleLineTitle"}
prefixes = {"android": A, "app": APP}
def attr_name(name):
    prefix, local = name.split(":", 1)
    return prefixes[prefix] + local

count = 0
for name, original in snapshot["preferences"].items():
    root = xml("xml/" + name)
    current = {}
    for node in root.iter():
        key = node.get(A + "key")
        if not key:
            continue
        assert key not in current, f"{name}: duplicate key {key}"
        current[key] = node
    for key, spec in original.items():
        assert key in current, f"{name}: missing {key}"
        node = current[key]
        assert node.tag == spec["tag"], f"{name}: changed type of {key}"
        before = {attr_name(k): v for k, v in spec["attrs"].items()}
        after = {k: v for k, v in node.attrib.items() if k not in cosmetic and k != A + "key"}
        assert before == after, f"{name}: changed functional attributes of {key}: {before} != {after}"
        count += 1
    allowed = {"instrument_help"} if name == "prefs_live_instruments.xml" else set()
    assert set(current) == set(original) | allowed, f"{name}: unexpected preference inventory"
assert xml("xml/prefs_navigation.xml").find(".//intent").get(A + "targetClass") == \
       "app.organicmaps.settings.RoutingOptionsActivity"
assert "R.string.es_instruments_explanation" in java("settings/LiveInstrumentsFragment.java")

# All new UI strings must exist exactly once in both languages.
refs = set()
for path in JAVA.rglob("*.java"):
    refs.update(re.findall(r"R\.string\.(es_ui_\w+)", path.read_text(encoding="utf-8")))
for path in ROOT.rglob("*.xml"):
    if path.parent.name.startswith(("layout", "xml")):
        refs.update(re.findall(r"@string/(es_ui_\w+)", path.read_text(encoding="utf-8")))
for locale in ("values", "values-ru"):
    strings = Counter(node.get("name") for node in xml(locale + "/strings.xml").findall("string"))
    for name in refs:
        assert strings[name] == 1, f"{locale}: missing or duplicate {name}"
for name in ("es_bottom_sheet_section.xml", "es_instrument_button_primary.xml",
             "es_instrument_button_secondary.xml"):
    xml("layout/" + name)

# Android versions before API 26 restrict log tags to 23 characters.
for cls in ("DiagnosticChartPreference", "InstrumentDisplayPreference"):
    source = java("settings/" + cls + ".java")
    for tag in re.findall(r'android\.util\.Log\.[vdiew]\("([^"]+)"', source):
        assert len(tag) <= 23, f"Overlong log tag: {tag}"

print(f"ExploreSense UI source checks passed: {count} preserved preference entries, "
      f"{len(refs)} localized UI labels, map/menu/route/layer/saved-object controls")
