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
                 "this::onTrackRecordingOptionSelected", "this::showQrActions",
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
           for m in ("OUTDOORS", "ISOLINES"))
assert "availableLayers.add(Mode.SUBWAY)" not in java("maplayer/LayersUtils.java")
assert "SubwayManager.isEnabled()" not in controller
assert "Framework.nativeSetTransitSchemeEnabled(false)" in activity
for name, expected_ids in (
        ("item_bookmark_category.xml", ("checkbox", "name", "size", "drag_handle", "more")),
        ("item_bookmark_button.xml", ("image", "text")),
        ("item_bookmark_group_list_header.xml", ("text_message", "button"))):
    assert all(ids(xml("layout/" + name))[i] == 1 for i in expected_ids), name

# Search, downloader and place pages: stable view IDs and action callbacks.
for name, expected_ids in (
        ("item_search_result.xml", ("title", "description", "region", "distance", "open", "es_search_result_meta")),
        ("fragment_search.xml", ("toolbar", "tabs", "pages", "tab_frame", "results_frame", "recycler",
                                 "placeholder", "download_suggest_frame", "open_contact_picker")),
        ("toolbar_search_controls.xml", ("back", "query", "progress", "clear", "voice_input")),
        ("fragment_downloader.xml", ("fab", "action", "check_updates", "recycler", "placeholder")),
        ("downloader_item.xml", ("downloader_status_frame", "name", "found_name", "subtitle", "size")),
        ("place_page_preview.xml", ("tv__title", "tv__secondary_title", "tv__subtitle", "tv__address",
                                    "tv__open_state", "rating_container", "tv__rating_num", "rating_stars",
                                    "tv__num_reviews", "downloader_status_frame", "tv__downloader_details",
                                    "es_place_qr_button", "share_button", "close_button", "es_place_compass",
                                    "direction_frame", "av__direction", "tv__straight_distance",
                                    "category_container", "item_icon", "tv__category", "edit_Bookmark",
                                    "place_page_bookmark_fragment", "osm_description_container",
                                    "tv__osm_description", "place_page_track_fragment")),
        ("place_page_latlon.xml", ("ll__place_latlon", "iv__place_latlon", "tv__place_latlon", "es_coordinate_format_button")),
        ("place_page_bookmark_fragment.xml", ("tv__bookmark_notes", "es_attach_note", "es_linked_note_text",
                                              "es_edit_linked_note", "es_detach_note")),
        ("placepage_track_fragment.xml", ("es_saved_track_analysis", "es_saved_track_rests",
                                          "es_saved_track_measurements", "es_saved_track_graph", "elevation_profile"))):
    assert all(ids(xml("layout/" + name))[i] == 1 for i in expected_ids), name

downloader = xml("layout/fragment_downloader.xml")
nodes = {v.get(A + "id"): v for v in downloader if v.get(A + "id")}
assert nodes["@+id/fab"].tag == "com.google.android.material.button.MaterialButton"
assert nodes["@+id/fab"].get(A + "text") == "@string/es_ui_add_maps"
for upper, lower in (("recycler", "fab"), ("placeholder", "fab"), ("fab", "action"), ("action", "check_updates")):
    assert nodes["@+id/" + upper].get(A + "layout_above") == "@id/" + lower
for action in ("setAvailableMapsMode()", "MapTerrainDownloads.request(", "startUpdate(country)", "nativeCancel", "warn3gAndRetry", "startCheckUpdates()"):
    assert action in java("downloader/BottomPanel.java"), action
for action in ("showSingleResultOnMap", "setQuery(result.suggestion", "formatOpeningHours"):
    assert action in java("search/SearchAdapter.java"), action
for action in ("showAllResultsOnMap()", "mContactPickerLauncher.launch"):
    assert action in java("search/SearchFragment.java"), action
for action in ("showSelectedPointQr()", "showBigDirection()", "showCoordinateFormats"):
    assert action in java("widget/placepage/PlacePageView.java"), action

search = xml("layout/fragment_search.xml")
pager = next(node for node in search.iter() if node.get(A + "id") == "@+id/pages")
assert pager.get(A + "layout_height") == "0dp" and pager.get(A + "layout_weight") == "1"
toolbar = next(node for node in search.iter() if node.get(A + "id") == "@+id/toolbar")
assert not toolbar.get(APP + "layout_scrollFlags")
panel = java("maplayer/MapDataPanel.java")
fields = panel.split("public enum Field", 1)[1].split("public final String key", 1)[0]
assert set(re.findall(r'\b[A-Z_]+\("([a-z_]+)",', fields)) == {
    "coordinates", "accuracy", "altitude", "speed", "course", "age", "source",
    "magnetic_heading", "true_heading", "pressure", "pressure_altitude", "calibrated_altitude",
    "auto_altitude", "vertical_speed", "temperature", "humidity", "light", "map_zoom"}
for action in ("mView.setOnClickListener(v -> onConfigure.run())", "mMeasurements.subscribe(requested)",
               "mSubscription.close()", "es_panel_last_fix"):
    assert action in panel, action

# Object editor and interactive track/route charts.
for name, expected_ids in (
        ("fragment_edit_bookmark.xml", ("toolbar", "save", "es_object_editor_scroll")),
        ("edit_bookmark_common.xml", ("rl__bookmark_details", "ll__bookmark_name", "edit_bookmark_name_input",
                                      "et__bookmark_name", "rl__bookmark_set", "tv__bookmark_set_title",
                                      "tv__bookmark_set", "divideerrr", "iv__bookmark_color",
                                      "es_object_color_label", "et__description")),
        ("elevation_profile_internal.xml", ("title_container", "title", "es_elevation_statistics",
                                           "ascent_container", "ascent", "descent_container", "descent",
                                           "max_height_container", "max_altitude", "min_elevation_container",
                                           "min_altitude", "chart_container", "es_chart_reset_zoom",
                                           "difficulty_container", "difficulty_level_1", "difficulty_level_2",
                                           "difficulty_level_3", "time_container", "time")),
        ("elevation_profile.xml", ("elevation_profile_chart", "floating_marker", "highest_altitude", "lowest_altitude"))):
    assert all(ids(xml("layout/" + name))[i] == 1 for i in expected_ids), name
editor = java("widget/placepage/EditBookmarkFragment.java")
for action in ("saveButton.setOnClickListener(v -> saveBookmark())", "saveButton.setOnClickListener(v -> saveTrack())",
               "selectBookmarkSet()", "selectBookmarkColor()", "clearAndFocus(mEtName)",
               "NoteLinks.withEditedDescription", "notifyCategoryChanging", "notifyParametersUpdating"):
    assert action in editor, action
assert "int from = mColor;" in editor
renderer = java("widget/placepage/ElevationProfileViewRenderer.java")
for action in ("mProfileChart.fitScreen()", "setVerticalScale(ProfileDisplayScale.NORMAL)",
               "scale.chartHeight(mNormalPlotHeight,mFixedVerticalPixels)", "mChartController.setRouteData(profile)",
               "mChartController.setMeasurementData(trackId, graph)", "onChartElevationActivePointChanged",
               "onChartCurrentPositionChanged"):
    assert action in renderer, action
chart = java("ChartController.java")
assert "mChart.setScaleXEnabled(true)" in chart and "mChart.setTouchEnabled(true)" in chart
track = java("widget/placepage/sections/PlacePageTrackFragment.java")
for action in ("TrackAnalysisPresentation.show", "TrackRestPresentation.show", "TrackMeasurementPresentation.show",
               "TrackRecorder.nativeSavedElevationGraph", "TrackRecorder.nativeSavedMeasurementGraph",
               "TrackMeasurementGraph.altitudeProfile", "renderOriginalProfile", "renderMeasurements"):
    assert action in track, action
analysis = java("location/TrackAnalysisPresentation.java")
for field in ("geometry", "span", "gaps", "coverage", "recorded", "moving", "slow",
              "avg", "moving_avg", "max", "help"):
    assert "R.string.es_track_analysis_" + field in analysis, field
assert "TrackRestPresentation.summary" in analysis
measurement = java("location/TrackMeasurementPresentation.java")
for field in ("count", "range", "mean", "sources", "quality"):
    assert "R.string.es_track_measurement_" + field in measurement, field
assert "fields.length * STRIDE" in measurement and "field.id - 1" in measurement
assert "R.string.es_track_measurements_statistics_help" in measurement

# Astronomy and foreground instruments: retain inputs, computations, controls and lifecycle.
astro = java("settings/AstronomyFragment.java")
for token in ("R.string.es_astro_latitude", "R.string.es_astro_longitude",
              "R.string.es_astro_rod", "usePosition()", "pickDate()", "pickTime()",
              "R.string.es_astro_now", "R.string.es_astro_utc", "calculate()",
              "calculateCalendar(false)", "calculateCalendar(true)", "shiftHour(-1)",
              "shiftHour(1)", "startPlayback()", "stopPlayback()", "dayChart.setSelectionListener",
              "Astronomy.events(Body.SUN", "Astronomy.events(Body.MOON", "Body.POLARIS",
              "Astronomy.shadow", "R.string.es_astro_help", "timelineMoment.setText",
              "int days = week ? 7 : 1"):
    assert token in astro, token
tilt = java("settings/TiltInstrumentFragment.java")
for token in ("sensor.subscribe()", "subscription.close()", "reading.rightDeg",
              "reading.topDeg", "reading.slopeDeg", "R.string.es_tilt_motion_warning"):
    assert token in tilt, token
speed = java("maplayer/SpeedometerDialog.java")
for token in ("fix.hasSpeed()", "MAX_FIX_AGE_NS", "fix.hasSpeedAccuracy()",
              "LocationState.nativeSwitchToNextMode()", "UnitLocale.getUnits()",
              "mHandler.removeCallbacks(mRefresh)"):
    assert token in speed, token
diagnostics = xml("xml/prefs_measurement_diagnostics.xml")
assert {node.get(A + "key") for node in diagnostics if node.get(A + "key")} == {
    "diagnostics_explanation", "diagnostics_providers", "diagnostics_chart",
    "diagnostics_satellites", "diagnostics_sensor_live", "diagnostics_test_button",
    "diagnostics_test_result", "diagnostics_nmea", "diagnostics_raw",
    "diagnostics_provider_list", "diagnostics_sensor_list"}
diag = java("settings/MeasurementDiagnosticsFragment.java")
for token in ("getSensorList(Sensor.TYPE_ALL)", "putInt(SENSOR_INDEX, n)",
              "identity(sensor).equals", "specifications(selected)", "startSensor()",
              "stopSensor()", "providerTest.start()", "providerTest.stop()",
              "rawGnss.start()", "rawGnss.stop()", "setDetailedDiagnostics(false)",
              "chart.offer(timestamp, values)", "chart.updateSatellites"):
    assert token in diag, token
diag_chart = java("settings/DiagnosticChartPreference.java")
for token in ("HISTORY_NS = 60_000_000_000L", "CAPACITY = 601", "MAX_CHANNELS = 4",
              "MAX_BARS = 16", "satellites.usedInFix", "getCn0DbHz", "sample.time-previousTime"):
    assert token in diag_chart, token
instrument = java("settings/InstrumentDisplayPreference.java")
for token in ("CompassRose.draw", "HeadingAnimation", "sample.isFresh(now)", "Math.abs(speed.value)"):
    assert token in instrument, token

# QR exchange, coordinate formats and workspace inventory reachability.
for token in ("showQrActions()", "R.string.es_qr_scan", "R.string.es_qr_my_location",
              "R.string.es_qr_map_center", "scanQrCode()", "showCurrentPositionQr()",
              "beginQrCenterSelection()", "mQrCenterSelection=true", "PointQrDialog.show",
              "Framework.nativeGetLatLonAtScreenPixel(x,y)", "QrPointPayload.normalize",
              "R.string.es_qr_confirm_title"):
    assert token in activity, token
qr = java("maplayer/PointQrDialog.java")
for token in ("ExploreCoordinates.geoUri", "EncodeHintType.MARGIN, 4",
              "ErrorCorrectionLevel.M", "canvas.drawColor(Color.WHITE)",
              "Utils.copyTextToClipboard(requireContext(),uri)"):
    assert token in qr, token
scanner = java("maplayer/QrScannerActivity.java")
for token in ("RequestPermission()", "Manifest.permission.CAMERA", "OpenDocument()",
              "mImagePicker.launch", "QrPointPayload.normalize", "bindToLifecycle",
              "mProvider.unbind", "mAcceptFrames", "mGeneration", "image.close()"):
    assert token in scanner, token
place = java("widget/placepage/PlacePageView.java")
for token in ("CoordinatesFormat.LatLonDecimal", "CoordinatesFormat.LatLonDDM",
              "CoordinatesFormat.LatLonDMS", "CoordinatesFormat.UTM", "CoordinatesFormat.MGRS",
              "CoordinatesFormat.SK42Decimal", "CoordinatesFormat.SK42GaussKruger",
              "CoordinatesFormat.OLCFull", "CoordinatesFormat.OSMLink", "CoordinatesFormat.CoMapsLink",
              "PREF_COORDINATES_FORMAT", "showCoordinateFormats", "showCoordinateCopies",
              "PlacePageUtils.copyToClipboard", "format.isLink()"):
    assert token in place, token
workspace = java("settings/WorkspaceSettingsFragment.java")
for token in ("reviewed.inventory.entries()", "MapManager.nativeListWorkspaceInstalledMaps(installed)",
              "registered.contains(key.id())", "PAGE_SIZE=30", "add.accept(rows.get(i))",
              "select.accept(start-PAGE_SIZE)", "select.accept(end)", "session==reviewed",
              "actions(entry)", "adopt(key)", "WorkspaceHistory.State.CONFLICT",
              "current.mergeAdditions", "current.synchronize", "current.remove",
              "current.reviewRemoval", "current.adoptMap", "current.previewNoteSync",
              "markdownOverview()", "markdownAutomaticMode()"):
    assert token in workspace, token

# Notes: keep one editable source, explicit link navigation and full-reader fallback.
notes = java("settings/NotesFragment.java")
for token in ("setNoteMode(NoteMode.INLINE)", "NoteMode.SOURCE", "NoteMode.READ", "NoteMode.PREVIEW",
              "MarkdownSourceEdit.Command.TASK", "chooseTable", "chooseImage", "chooseCallout",
              "chooseLiveLink", "openNoteLink(reviewed,link.ref())", "editor.setSelection(link.start(),link.end())",
              "MarkdownTasks.toggle(current,reviewedSource,offset)", "MarkdownMapLinks.parse(ref.target)",
              "showBacklinks()", "moveHistory(true)", "moveHistory(false)", "currentLink(token,expected,reviewed)"):
    assert token in notes, token
inline = java("settings/MarkdownInlineEditor.java")
for token in ("MarkdownNoteLinks.inline(source,parse)", "MarkdownCallouts.prepare",
              "new LinkMarker", "new CalloutMarker", "verifiedSource.contentEquals(editor.getText())",
              "generation!=hit.generation()", "composing()", "linkAction.open(hit.source(),hit.link())",
              "row.taskOffset", "new MarkdownBlockSpans.Photo", "new MarkdownBlockSpans.TableLine"):
    assert token in inline, token
table = java("settings/MarkdownBlockSpans.java")
for token in ("StaticLayout.Builder.obtain", "height(Paint paint)", "fm.ascent=Math.min",
              "text.getLineLeft(0)", "text.getLineRight(0)", "task.table"):
    assert token in table, token
reader = java("settings/MarkdownPreview.java")
for token in ("MarkdownCallouts.FoldState", "folds.toggle", "callout.collapsed", "MarkdownNoteLinks.prepare",
              "MarkdownTasks", "builder.linkResolver((target, link) -> {})"):
    assert token in reader, token

# Navigation and adaptive controls. Both navigation orientation layouts
# retain the shared top/bottom views and all active actions.
for name in ("layout/layout_nav.xml", "layout-land/layout_nav.xml"):
    root = xml(name)
    assert all(ids(root)[i] == 1 for i in ("navigation_frame", "nav_bottom_sheet", "nav_bottom_sheet_nav_bar"))
    assert {node.get("layout") for node in root.iter("include")} == {
        "@layout/layout_nav_top", "@layout/layout_nav_bottom"}
nav_top = xml("layout/layout_nav_top.xml")
assert all(ids(nav_top)[i] == 1 for i in ("nav_next_turn_frame", "nav_next_next_turn_frame",
    "street_frame", "street", "distance", "circle_exit", "lanes", "nav_speed_limit", "nav_current_speed"))
street = next(node for node in nav_top.iter() if node.get(A+"id") == "@+id/street_frame")
assert street.get(APP+"layout_constraintStart_toEndOf") == "@id/nav_next_turn_container"
nav_bottom = xml("layout/layout_nav_bottom.xml")
assert all(ids(nav_bottom)[i] == 1 for i in ("nav_bottom_frame","line_frame","es_nav_actions",
    "navigation_progress","settings","track_recording","stop"))
assert ids(nav_bottom)["tts_volume"] == 0
summary = xml("layout/layout_nav_bottom_numbers.xml")
assert summary.tag == "app.organicmaps.widget.AdaptiveActionRow"
assert all(ids(summary)[i] == 1 for i in ("eta_container","eta_value","eta_am_pm","eta_destination",
    "eta_icon","es_nav_time_summary","time_values_container","time_hour_value","time_hour_dimen",
    "time_minute_value","time_minute_dimen","distance_container","distance_value","distance_dimen",
    "dots_switch","routing_state","rebuild_route","rebuilding_route_progress_bar"))
nav = java("widget/menu/NavMenu.java")
for token in ("toggleNavMenu()", "toggleInfoDisplay()", "mRouteProgress.setOnClickListener",
              "pref_nav_menu_final_destination", "Framework.nativeAutoReroute()", "onStopClicked()",
              "onSettingsClicked()", "onTrackRecordingClicked()", "setIntermediateStopsProgress"):
    assert token in nav, token
assert "TtsPlayer.setEnabled" not in nav
router = xml("layout/routing_plan.xml")
toolbar = next(node for node in router.iter() if node.get(A+"id") == "@+id/toolbar")
modes = next(node for node in toolbar.iter() if node.get(A+"id") == "@+id/es_route_modes_scroll")
assert modes.get(A+"layout_toEndOf") == "@id/back" and modes.get(A+"layout_toStartOf") == "@id/routing_options_btn"
assert all(ids(modes)[i] == 1 for i in ("route_type","progress_frame","vehicle","pedestrian",
    "transit","bicycle","ruler","progress_vehicle","progress_pedestrian","progress_transit","progress_bicycle","progress_ruler"))
adaptive = java("widget/AdaptiveActionRow.java")
assert "child.getVisibility()==GONE" in adaptive and "required>available" in adaptive
assert "setOrientation(stacked?VERTICAL:HORIZONTAL)" in adaptive
assert "dp(680)" in java("settings/InstrumentPage.java")
for cls in ("TimeInstrumentFragment","StepCounterFragment","AstronomyFragment"):
    assert "page.buttonRow(" in java("settings/"+cls+".java")
chooser = xml("layout/position_chooser.xml")
assert all(ids(chooser)[i] == 1 for i in ("toolbar_point_chooser","done"))
assert "mPointChooser.findViewById(R.id.done).setOnClickListener" in activity
assert "SOFT_INPUT_ADJUST_RESIZE" in java("util/PaletteAlertDialogBuilder.java")
details = xml("layout/place_page_details.xml")
assert sum(v.get("layout") == "@layout/place_page_latlon" for v in details.iter("include")) == 1

# Audit repairs: revalidate workspace decisions and live visual actions.
assert "currentResourceReview(WorkspaceSession reviewed)" in workspace
assert workspace.count("currentResourceReview(current)") >= 7
assert "name==null || name.isEmpty()?id:name" in workspace
assert "accessibility.addAccessibilityStateChangeListener(accessibilityChanged)" in inline
assert "accessibility.removeAccessibilityStateChangeListener(accessibilityChanged)" in inline
assert "accessibility!=null && accessibility.isEnabled()" in inline
assert "width>=32" in inline
form = java("settings/InstrumentPage.java")
assert "onMeasure(int widthSpec,int heightSpec)" in form
assert "params.width=Math.min(available,dp(680))" in form

# Pinned notes header is separate from scrollable document insets.
assert notes.count("page.buttonRow(notesHeader)") == 2
assert "setOnApplyWindowInsetsListener(notesHeader" in notes
assert "headerPadding+safe.left" in notes and "headerPadding+safe.right" in notes

# Lifecycle audit: preserve only requested results, reject old UI decisions and
# only deliver selected QR images from the active scanner.
for token in ('saveForm(lastViewState)', 'out.putBoolean("moment_calculated"',
              'out.putBoolean("date_calculated"', 'out.putBoolean("week_calculated"',
              'state.getLong("week_anchor",selected)', 'token==pickerGeneration',
              'dismissMomentPicker();', 'latitude.removeTextChangedListener(inputs)'):
    assert token in astro, token
timers = java("settings/TimeInstrumentFragment.java")
for token in ("getView()!=reviewedView", "configureDialog!=dialog",
              "current.remainingMs!=timer.remainingMs", "current.deadlineMs!=timer.deadlineMs",
              "dismissConfigureDialog();", "handler.removeCallbacks(refresh)"):
    assert token in timers, token
for token in ("mPendingImagePoint=result", "if(mResumed) deliverImageResult()",
              "if (mImageResultReady) deliverImageResult()",
              "if(!mResumed || !mImageResultReady || isFinishing() || isDestroyed())"):
    assert token in scanner, token
for token in ("sensorListener==this && isResumed()", "sensorListener=null;",
              "sensors.unregisterListener(old)", "handler.removeCallbacks(refresh)"):
    assert token in diag, token

# Final editor/graph audit: restored child picker and stale graph decisions.
assert "dialogFragment.showNow(manager,COLOR_PICKER)" in editor
assert "public void onBookmarkColorSet(int colorPos)" in editor
assert "getParentFragment() instanceof OnBookmarkColorChangeListener parentListener" in java(
    "widget/placepage/BookmarkColorDialogFragment.java")
for token in ("token!=mSelectionGeneration", "getView()!=reviewedView",
              "mGraphDialog!=dialog", "invalidateGraphReview();"):
    assert token in track, token

# Post-redesign phone feedback: theme-safe icons and reduced editor churn.
menu_adapter = java("util/bottomsheet/MenuAdapter.java")
assert "iv.setColorFilter(viewHolder.getTitleTextView().getCurrentTextColor(),PorterDuff.Mode.SRC_IN)" in menu_adapter
assert menu_adapter.index("iv.setImageResource(item.iconRes)") < menu_adapter.index("iv.setColorFilter(")
assert "iv.clearColorFilter();" in menu_adapter
for token in ("boolean pending;", "String source = editor.getText().toString();",
              "editor.setSelectionListener(this::scheduleMarkers)",
              "if(visible==marker.attached) continue;", "planMarkers(value,width)",
              "if(original[0]==null) original[0]=parser.parse(source)",
              "generation==token && block.image()", "editor.beginBatchEdit()"):
    assert token in inline, token
for token in ("equalsForTextMeasurement(paint)", "if(matchesPaint(paint)) return;",
              "layouts[i].draw(canvas)", "StaticLayout text=layouts[cell]"):
    assert token in table, token
assert "refreshEditedSource(after)" in notes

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
    allowed = {"instrument_help", "instrument_gnss_egm2008"} if name == "prefs_live_instruments.xml" else \
        {"pref_screen_terrain_data"} if name == "prefs_main.xml" else set()
    assert set(current) == set(original) | allowed, f"{name}: unexpected preference inventory"
assert xml("xml/prefs_navigation.xml").find(".//intent").get(A + "targetClass") == \
       "app.organicmaps.settings.RoutingOptionsActivity"
assert "R.string.es_instruments_explanation" in java("settings/LiveInstrumentsFragment.java")

# DEM management remains explicitly user initiated and uses the existing theme.
dem = java("settings/TerrainDataFragment.java")
for token in ("ActivityResultContracts.OpenDocument()", "token!=generation",
              "TerrainData.execute(", "new InstrumentPage(requireContext())",
              "TerrainData.importTile(", "TerrainData.select(context,null)"):
    assert token in dem, token
assert xml("xml/prefs_main.xml").find(".//*[@"+A+"key=\'pref_screen_terrain_data\']").get(APP+"fragment") == \
       "app.organicmaps.settings.TerrainDataFragment"

# Map-driven DEM selection is reachable and only prepares editable bounds.
assert "this::openTerrainForMap" in menu
assert "TerrainMapRegion.envelope(center,points)" in activity
assert "TerrainDataFragment.EXTRA_REGION" in activity
assert "getDoubleArray(EXTRA_REGION)" in dem
assert "review.regions()" in dem
assert "TerrainDataFragment.class" in java("settings/TerrainDataActivity.java")
manifest = ET.parse(ROOT.parent / "AndroidManifest.xml").getroot()
dem_activity = manifest.find(".//activity[@"+A+"name='app.organicmaps.settings.TerrainDataActivity']")
assert dem_activity is not None and dem_activity.get(A+"exported") == "false"

# Explicit combined region download retains independent map consent.
bundle = java("downloader/MapTerrainDownloads.java")
assert "MapTerrainDownloads.request(" in java("downloader/DownloaderAdapter.java")
assert "MapTerrainDownloads.request(" in java("downloader/BottomPanel.java")
assert "WorkspaceMapDownloads.request(activity,root,onAccept)" in bundle
assert "MapManagerHelper.warn3gAndDownload(activity,root,onAccept)" in bundle
assert "nativeGetTerrainLeafBounds(root)" in bundle
assert "submitMaps(null)" in dem and "submitMaps(review)" in dem
assert "mapSubmitted=true;" in dem and "review.regions().equals(mapRegions)" in dem
assert "nativeGetTerrainLeafBounds(mapRoot)" in dem

# Global map policy is separate from the active DEM and explicit regional download.
assert "TerrainData.mapDownloadMode(activity)" in bundle
assert "MapDownloadMode.OFF" in bundle
assert "requestTerrain(" in bundle and "EXTRA_TERRAIN_ONLY" in bundle
assert "MapTerrainDownloads.requestTerrain(mActivity,id,name)" in java("downloader/DownloaderAdapter.java")
assert "TerrainData.setMapDownloadMode(context,mode)" in dem
assert "TerrainCatalog.production(root)" in java("terrain/TerrainData.java")
assert "TerrainData.createHgt(" not in dem and "NASADEM / HGT" not in dem and "SRTM / HGT" not in dem
assert "d.usableForTerrain()" in dem
assert "R.string.es_ui_dem_legacy_inactive" in dem
assert "prepareMapReview(preferredProvider)" in dem
assert "if(terrainOnly || mapSubmitted)" in dem
assert "if(mapRoot!=null && !terrainOnly)" in dem
assert "es_ui_dem_change_resolution" in dem

# Geoid installation is explicit, never triggered from normalization or status.
geoid = java("terrain/GeoidData.java")
assert "GeoidData.install(context,stop::get)" in dem
assert "inventory.geoid()==GeoidData.State.MISSING" in dem
assert "confirmGeoidDownload()" in dem and "downloadStop.set(true)" in dem
assert "connection.setInstanceFollowRedirects(false)" in geoid
assert "GeoidDownloadPolicy.requireAllowed(url)" in geoid
assert "GeoidDownloadPolicy.redirect(url" in geoid
assert "Egm2008Resource.install(directory(context)" in geoid
assert "HeightReference.normalize(height,point," in geoid

# Live EGM2008 conversion must use independent GPS and never platform MSL.
phone = java("measurements/PhoneMeasurements.java")
assert "GeoidData.normalize(context," in phone
assert "TerrainGrid.Datum.WGS84_ELLIPSOID" in phone
assert "PlatformMslAltitude" not in phone
assert "Build.VERSION.SDK_INT < 26" in phone
assert "normalizedFix.pairsWith(" in phone
assert "locationEpoch != location.getBarometerGpsEpoch()" in phone
assert "latestGnssHeight()" in java("settings/LiveInstrumentsFragment.java")

# Terrain-aware astronomy is a separate explicit request; ordinary ephemeris is retained.
assert "TerrainObserverTools.sun(" in astro
assert "point.equals(currentPosition)" in astro and "phone.latestActualHeight()" in astro
assert "TerrainData.calculate(context," in astro
assert "terrainStop!=stop || !isResumed()" in astro
assert "stopObserverMeasurements();" in astro
assert "TerrainGrid.Datum.EGM2008" in astro
assert "Astronomy.events(Body.SUN" in astro

# Event azimuths are derived from each crossing and use independent roses.
assert "SolarEventDirections.ordinary(" in astro
assert "SolarEventDirections.terrain(solar)" in astro
assert "ordinaryRose.show(directions," in astro and "terrainRose.show(directions," in astro
assert "terrainRose.show(null,null,null)" in astro and "ordinaryRose.show(null,null,null)" in astro
assert "Measurement.Quantity.TRUE_HEADING_DEG" in astro
assert "solarSubscription.close()" in astro
assert "terrainMain.removeCallbacks(refreshSolarOrientation)" in astro
assert "SolarEventDirections.ordinaryCurrent(point,now)" in astro
assert "SolarEventDirections.terrainCurrent(horizon,now)" in astro
assert "SolarEventDirections.screenBearing(event.azimuthDegrees(),heading)" in astro
assert "SolarEventDirections.screenBearing(current.azimuthDegrees(),heading)" in astro
assert "R.string.es_ui_astro_unknown_rise" in astro
assert "R.string.es_ui_astro_unknown_set" in astro
assert "event.azimuthDegrees()" in astro
assert "DashPathEffect" in astro

# Route DSM profile must not silently use synthetic MWM elevations.
route_profile = java("routing/RouteElevationDialog.java")
assert "Framework.nativeGetRouteTerrainGeometry()" in route_profile
assert "Framework.nativeGetRouteTerrainId()!=id" in route_profile
assert "TerrainData.routeProfile(context,selected,vertices,stop::get)" in route_profile
assert "renderer[0].renderRoute(result.chart())" in route_profile
assert "renderer[0].renderTerrainPartial(p,runs)" in route_profile
assert "RouteTerrainProfile.knownRuns(p)" in route_profile
assert "MAX_DRAWABLE_RUNS" in route_profile
assert "setTerrainRouteData(profile,runs)" in java("widget/placepage/ElevationProfileViewRenderer.java")
assert "Framework.nativeGetRouteElevationSamples()" not in route_profile
assert "if(result.permitsMwmFallback())" in route_profile
assert "Framework.nativeGetMwmRouteSnapshot()" in route_profile
assert "Framework.nativeReadMwmRouteProfile(names,refs,edges,stop)" in route_profile
assert "Arrays.deepEquals(snapshot,Framework.nativeGetMwmRouteSnapshot())" in route_profile
assert "selected,vertices,stop::get).permitsMwmFallback()" in route_profile
assert "es_ui_route_dem_changed" in route_profile
assert "renderer[0].renderMwmRoute(profile)" in route_profile
assert "RouteTerrainDownloadDialog.show(activity,id,selected,vertices)" in route_profile
assert route_profile.index("RouteTerrainDownloadDialog.show(activity,id,selected,vertices)") < route_profile.index("TerrainData.execute(()->{")
assert "es_ui_route_dem_corridor" in java("routing/RouteTerrainDownloadDialog.java")
assert "TerrainData.prepareRouteDownload(context,selected,provider,vertices,radiusMeters,stop::get)" in java("routing/RouteTerrainDownloadDialog.java")
assert "TerrainData.downloadRoute(context,selected,vertices,radiusMeters,request" in java("routing/RouteTerrainDownloadDialog.java")
route_download = java("routing/RouteTerrainDownloadDialog.java")
for action in ("TerrainData.prepareRouteDownload", "TerrainData.downloadRoute",
               "request.allowed()", "TerrainData.selectRouteSource", "action.setOnClickListener",
               "dialog.setOnDismissListener", "Framework.nativeGetRouteTerrainId()==id"):
    assert action in route_download, action
assert "setMwmRouteData(profile)" in java("widget/placepage/ElevationProfileViewRenderer.java")
assert "Framework.generateRouteAltitudeChart(" not in java("routing/RoutingBottomMenuController.java")

# All new UI strings must exist exactly once in both languages.
refs = set()
for path in JAVA.rglob("*.java"):
    refs.update(re.findall(r"R\.string\.(es_ui_\w+)", path.read_text(encoding="utf-8")))
for path in ROOT.rglob("*.xml"):
    if path.parent.name.startswith(("layout", "xml")):
        refs.update(re.findall(r"@string/(es_ui_\w+)", path.read_text(encoding="utf-8")))
for locale in ("values", "values-ru"):
    # Android merges every resource XML in a values directory, not only strings.xml.
    # Count declarations across files to detect both missing translations and duplicates.
    strings = Counter(
        node.get("name")
        for path in sorted((ROOT / locale).glob("*.xml"))
        for node in xml(path.relative_to(ROOT))
        if node.tag == "string" or (node.tag == "item" and node.get("type") == "string")
    )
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
      f"{len(refs)} localized UI labels, map/menu/route/layer/search/download/place/editor/chart/track/instrument/astronomy/diagnostic/QR/coordinate/workspace/notes/navigation/adaptive controls")
