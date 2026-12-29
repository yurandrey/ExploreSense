#!/usr/bin/env python3
"""Compare the UI redesign with the last working source checkpoint.

This is a source inventory and syntax gate, not Android compilation.
Run after fetching the pinned baseline commit.
"""
from collections import Counter
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
BASE = "b4d533ed4b13de65ff72a177a8e58ae4fc371418"
A = "{http://schemas.android.com/apk/res/android}"
RES = "android/app/src/main/res/"

def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)

def inventory(data):
    result = {}
    for node in ET.fromstring(data).iter():
        ident = node.get(A + "id")
        if ident:
            key = ident.replace("@+id/", "").replace("@id/", "")
            result.setdefault(key, Counter())[node.tag] += 1
    return result

paths = git("diff", "--name-only", "-z", BASE, "HEAD").decode("utf-8").split("\0")
paths = [p for p in paths if p]
print(f"UI audit baseline {BASE}, {len(paths)} changed paths", flush=True)
java = []
layouts = 0
removed = []
changed = []
for path in paths:
    local = ROOT / path
    if local.is_file() and path.endswith(".java") and path.startswith("android/"):
        java.append(path)
    if not path.startswith(RES) or not path.endswith(".xml"):
        continue
    if local.is_file():
        ET.parse(local)
    if not path[len(RES):].startswith("layout"):
        continue
    layouts += 1
    old = subprocess.run(["git", "show", f"{BASE}:{path}"], cwd=ROOT,
                         capture_output=True)
    before = inventory(old.stdout) if old.returncode == 0 else {}
    after = inventory(local.read_bytes()) if local.is_file() else {}
    for ident, types in sorted(before.items()):
        if ident not in after:
            removed.append((path, ident, dict(types)))
        elif types != after[ident]:
            changed.append((path, ident, dict(types), dict(after[ident])))

for path, ident, types in removed:
    print(f"Removed layout ID: {path} {ident}: {types}")
for path, ident, old, new in changed:
    print(f"Changed layout ID type/count: {path} {ident}: {old} -> {new}")
# Explicitly reviewed changes. New exceptions must be justified rather than
# allowing the redesign to silently remove another control.
allowed_removed = {
    ("layout-land/map_buttons_bottom.xml", "btn_instruments"),
    ("layout-land/map_buttons_bottom.xml", "btn_weather"),
    ("layout/map_buttons_bottom.xml", "btn_instruments"),
    ("layout/map_buttons_bottom.xml", "btn_weather"),
    ("layout/layout_nav_bottom.xml", "tts_volume"),
}
allowed_types = {
    ("layout-land/map_buttons_bottom.xml", "map_buttons_bottom", "androidx.constraintlayout.widget.ConstraintLayout", "RelativeLayout"),
    ("layout/edit_bookmark_common.xml", "rl__bookmark_details", "RelativeLayout", "LinearLayout"),
    ("layout/edit_bookmark_common.xml", "rl__bookmark_set", "RelativeLayout", "LinearLayout"),
    ("layout/fragment_downloader.xml", "fab", "com.google.android.material.floatingactionbutton.FloatingActionButton", "com.google.android.material.button.MaterialButton"),
    ("layout/fragment_edit_bookmark.xml", "save", "com.google.android.material.imageview.ShapeableImageView", "com.google.android.material.button.MaterialButton"),
    ("layout/position_chooser.xml", "done", "com.google.android.material.floatingactionbutton.FloatingActionButton", "com.google.android.material.button.MaterialButton"),
}
# The previous MWM preview bitmap is now an explicit DEM profile action.
# Both variants and the single controller cast are reviewed together.
for layout in ("layout/altitude_chart_panel.xml", "layout-land/altitude_chart_panel.xml"):
    allowed_types.add((layout, "altitude_chart", "com.google.android.material.imageview.ShapeableImageView",
                       "com.google.android.material.button.MaterialButton"))
for ident in ("es_saved_track_analysis", "es_saved_track_graph",
              "es_saved_track_measurements", "es_saved_track_rests"):
    allowed_types.add(("layout/placepage_track_fragment.xml", ident, "Button", "com.google.android.material.button.MaterialButton"))
for path, ident, types in removed:
    assert (path[len(RES):], ident) in allowed_removed, f"Unreviewed removed ID: {path} {ident}"
for path, ident, old, new in changed:
    assert list(old.values()) == [1] and list(new.values()) == [1], f"Unreviewed ID count: {path} {ident}"
    assert (path[len(RES):], ident, next(iter(old)), next(iter(new))) in allowed_types, f"Unreviewed ID type: {path} {ident}"
# Check all Java references to the changed controls, not just files changed
# by this redesign. This deliberately does not pretend to infer Java types.
java_root = ROOT / "android/app/src/main/java"
for ident in sorted({i for _, i, *_ in removed + changed}):
    if ident in ("fab", "save", "done"): continue  # generic IDs shared by unrelated layouts
    matches = []
    for path in java_root.rglob("*.java"):
        for no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if re.search(r"\bR\.id\." + re.escape(ident) + r"\b", line):
                matches.append(f"{path.relative_to(ROOT)}:{no}: {line.strip()}")
    print(f"Reviewed ID references: {ident} ({len(matches)})")
    for match in matches:
        print(match)
    if ident == "altitude_chart":
        assert len(matches) == 1 and "RoutingBottomMenuController.java" in matches[0] and \
            "(MaterialButton)" in matches[0], "Unexpected route profile view type references"
    if ident == "tts_volume":
        assert not matches, "Obsolete speech control still referenced"
    if ident in ("es_saved_track_analysis", "map_buttons_bottom"):
        assert matches, f"Reference scan failed to find known active control: {ident}"
print(f"Layout audit: {layouts} changed layouts, {len(removed)} removed IDs, "
      f"{len(changed)} changed type/count entries", flush=True)
outside = [p for p in paths if p.startswith(("android/sdk/", "libs/", "data/", "3party/"))]
print(f"Native/SDK/map-data paths changed: {len(outside)}", flush=True)
for path in outside:
    print(path)
# Local resource existence (not AAPT2 linking). Include all Android module
# source-set resources because some app references intentionally target SDK.
resources = set()
classes = set()
for module in (ROOT / "android").iterdir():
    src = module / "src"
    if not src.is_dir():
        continue
    for source_set in src.iterdir():
        for directory in (source_set / "res").glob("*"):
            if not directory.is_dir():
                continue
            kind = directory.name.split("-", 1)[0]
            for file in directory.glob("*"):
                if not file.is_file():
                    continue
                if kind != "values":
                    resources.add((kind, file.name.split(".", 1)[0]))
                if file.suffix != ".xml":
                    continue
                if kind == "values":
                    for node in ET.parse(file).getroot():
                        name = node.get("name")
                        if name:
                            typ = node.get("type") if node.tag == "item" else node.tag
                            if typ in ("string-array", "integer-array"):
                                typ = "array"
                            if typ:
                                resources.add((typ, name))
                # IDs declared in any source-set XML, including <item>.
                for ident in re.findall(r"@\+id/([A-Za-z_][A-Za-z0-9_]*)",
                                        file.read_text(encoding="utf-8")):
                    resources.add(("id", ident))
        for language in ("java", "kotlin"):
            for file in (source_set / language).rglob("*"):
                if file.suffix in (".java", ".kt"):
                    classes.add(".".join(file.relative_to(source_set / language).with_suffix("").parts))

assert ("string", "es_ui_confirm_point") in resources
assert ("id", "es_nav_actions") in resources
assert "app.organicmaps.widget.AdaptiveActionRow" in classes
checked = set()
custom_classes = set()
missing = []
new_shorthand = []
for path in paths:
    local = ROOT / path
    if not local.is_file():
        continue
    if path.startswith("android/") and path.endswith(".java"):
        source = local.read_text(encoding="utf-8")
        refs = re.findall(r"\bR\.(string|id|layout|drawable|color|dimen|xml|menu|attr)\.(es_[A-Za-z0-9_]+)", source)
    elif path.startswith(RES) and path.endswith(".xml"):
        source = local.read_text(encoding="utf-8")
        refs = re.findall(r"[@?](string|id|layout|drawable|color|dimen|xml|menu|attr)/(es_[A-Za-z0-9_]+)", source)
        refs += [("style", v) for v in re.findall(r"@style/(MwmWidget\.M3\.[A-Za-z0-9_.]+)", source)]
        if path[len(RES):].startswith("layout"):
            before = subprocess.run(["git", "show", f"{BASE}:{path}"], cwd=ROOT, capture_output=True)
            old_counts = Counter(re.findall(r"android:(paddingHorizontal|paddingVertical|layout_marginHorizontal|layout_marginVertical)\s*=", before.stdout.decode("utf-8")))
            new_counts = Counter(re.findall(r"android:(paddingHorizontal|paddingVertical|layout_marginHorizontal|layout_marginVertical)\s*=", source))
            for attr, count in (new_counts - old_counts).items():
                new_shorthand.append((path, attr, count))
            for node in ET.fromstring(source).iter():
                for cls in (node.tag, node.get("class", "")):
                    if cls.startswith("app.organicmaps."):
                        custom_classes.add(cls)
                        if cls.split("$", 1)[0] not in classes:
                            missing.append((path, cls))
    else:
        continue
    for typ, name in refs:
        checked.add((typ, name))
        if (typ, name) not in resources:
            missing.append((path, f"{typ}/{name}"))
for path, name in missing:
    print(f"Unresolved local resource/class: {path}: {name}")
for path, attr, count in new_shorthand:
    print(f"API 26 shorthand added: {path}: {attr} (+{count})")
print(f"Local resource audit: {len(checked)} distinct project resources, "
      f"{len(custom_classes)} custom XML class names, {len(missing)} unresolved, "
      f"{len(new_shorthand)} API 26 shorthand groups", flush=True)
assert not missing, "Unresolved project resources or classes"
assert not new_shorthand, "New API 26 spacing shorthand; use explicit API 21-compatible sides"
if java:
    subprocess.run(["java", "tools/unix/CheckJavaSyntax.java", *java], cwd=ROOT, check=True)
