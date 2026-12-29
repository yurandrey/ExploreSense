#!/usr/bin/env python3
"""Read-only repository hygiene and licensing evidence; never builds an APK."""
from pathlib import Path
import hashlib
import html
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]

def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)

def require(condition, message):
    if not condition:
        raise RuntimeError(message)

def read(name):
    return (ROOT / name).read_text(encoding="utf-8")

license_text = read("LICENSE")
require("Version 3, 29 June 2007" in license_text and
        "END OF TERMS AND CONDITIONS" in license_text and len(license_text) > 33000,
        "GPLv3 text missing")
apache = (ROOT / "LICENSES/Apache-2.0.txt").read_bytes()
original = git("show", "c406ee979e38bb7eeb8c9d467cdf5e4c0687eed4:LICENSE")
require(apache == original, "Original Apache licence changed")
original_notice = git("show", "c406ee979e38bb7eeb8c9d467cdf5e4c0687eed4:NOTICE")
require((ROOT / "NOTICE").read_bytes().endswith(original_notice),
        "Original upstream NOTICE not preserved")
page = read("data/copyright.html")
match = re.search(r'<div class="section" id="exploresense-gpl-text">[\s\S]*?<pre[^>]*>([\s\S]*?)</pre>', page)
require(match is not None and html.unescape(match.group(1)) == license_text,
        "Offline GPL text differs from root LICENSE")
require('id="apache2-license"' in page, "Original Apache legal page missing")
require(read("android/app/src/main/assets/copyright.html") == page,
        "Android legal asset does not match shared legal page")
# The build-request marker is deliberately NOT pinned forever: later explicit
# checkpoint requests are permitted. Ensure the workflow retains path gating.
android_workflow = read(".github/workflows/android-check.yaml")
require("branches:\n      - main\n    paths:\n      - '.github/exploresense-build-request.txt'" in
        android_workflow, "Android checkpoint push gate changed")
ios = read(".github/workflows/ios-check.yaml").split("\njobs:", 1)[0]
require("workflow_dispatch:" in ios and not re.search(r"^  push:", ios, re.M),
        "iOS automatic build unexpectedly enabled")
require(not (ROOT / ".github/FUNDING.yml").exists() and
        not (ROOT / "funding.json").exists(), "Inherited funding metadata restored")
require("GPL-3.0-or-later" in read("README.md"), "README GPL scope missing")
require("GPL-3.0-or-later" in read("LICENSES/README.md"), "GPL scope missing")
for name in ("README.md", "CONTRIBUTING.md", "INSTALL.md", "SECURITY.md", "LICENSES/README.md",
             "docs/EXPLORESENSE_INDEX.md", "docs/EXPLORESENSE_STATUS.md",
             "docs/EXPLORESENSE_BUILD.md", "docs/EXPLORESENSE_LICENSE_AUDIT.md"):
    for target in re.findall(r"\]\(([^)]+)\)", read(name)):
        if ":" in target or target.startswith("#"):
            continue
        target = target.split("#", 1)[0]
        if target:
            require((ROOT / name).parent.joinpath(target).exists(),
                    f"Broken local documentation link: {name}: {target}")
print("Repository licence and documentation invariants passed")
print("GPL SHA-256:", hashlib.sha256((ROOT / "LICENSE").read_bytes()).hexdigest())

files = [p.decode("utf-8", "surrogateescape") for p in git("ls-files", "-z").split(b"\0") if p]
print("Tracked files:", len(files))
print("Workflow inventory (inspect trigger policy before moving main):")
for path in sorted(p for p in files if p.startswith(".github/workflows/")
                   and p.endswith((".yaml", ".yml"))):
    print("WORKFLOW", path)
    lines = read(path).splitlines()
    active = False
    for line in lines:
        if re.match(r'^["\']?on["\']?\s*:', line):
            active = True
        elif active and line and not line.startswith((" ", "\t", "#")):
            break
        if active:
            print("  " + line)
print("Pinned submodules:")
for line in git("ls-files", "-s").decode().splitlines():
    if line.startswith("160000 "):
        print(line)
print("Tracked licence/notice files (inventory only; not a compatibility certification):")
for path in sorted(files):
    basename = Path(path).name.lower()
    if basename.startswith(("license", "licence", "copying", "notice", "copyright")):
        print("LICENCE", path)
print("Tracked likely build outputs or signing material (review only, no deletion):")
for path in sorted(files):
    if path.lower().endswith((".apk", ".aab", ".jks", ".keystore", ".p12", ".pfx")):
        print("REVIEW", path)
print("Top-level paths:", ", ".join(sorted(set(p.split("/")[0] for p in files))))
print("Potentially restricted asset/data references (paths only):")
for token in ("Freepik", "gb-postcode-data"):
    result = subprocess.run(["git", "grep", "-I", "-l", "-F", token, "--",
                             "data", "android", "3party", "libs", "tools", "generator"],
                            cwd=ROOT, capture_output=True, text=True)
    require(result.returncode in (0, 1), "Provenance search failed")
    for path in result.stdout.splitlines():
        print("PROVENANCE", token, path)
print("Tracked packaging metadata:")
for path in sorted(p for p in files if p.startswith("packaging/") and
                   p.endswith((".xml", ".desktop", ".json", ".yaml", ".yml"))):
    print("PACKAGE", path)
print("No build, dependency resolution, licence inference or automatic deletion was performed.")
