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
print(f"Layout audit: {layouts} changed layouts, {len(removed)} removed IDs, "
      f"{len(changed)} changed type/count entries", flush=True)
outside = [p for p in paths if p.startswith(("android/sdk/", "libs/", "data/", "3party/"))]
print(f"Native/SDK/map-data paths changed: {len(outside)}", flush=True)
for path in outside:
    print(path)
if java:
    subprocess.run(["java", "tools/unix/CheckJavaSyntax.java", *java], cwd=ROOT, check=True)
