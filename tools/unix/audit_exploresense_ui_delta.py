#!/usr/bin/env python3
"""Compare the UI redesign with the last working source checkpoint.

This is a source inventory and syntax gate, not Android compilation.
Run after fetching the pinned baseline commit.
"""
from collections import Counter
from pathlib import Path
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
import re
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
if java:
    subprocess.run(["java", "tools/unix/CheckJavaSyntax.java", *java], cwd=ROOT, check=True)
