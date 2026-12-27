#!/usr/bin/env bash
# Standalone Java/JUnit check: no Android SDK, Gradle or APK.
# Checkpoint: explicit Markdown import and guarded two-way foreground synchronization.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# Validate the localized workspace UI references without an Android build.
python3 - <<'PY'
from pathlib import Path
import collections
import re
import xml.etree.ElementTree as ET
root = Path("android/app/src/main")
fragment = (root / "java/app/organicmaps/settings/WorkspaceSettingsFragment.java").read_text(encoding="utf-8")
notes_fragment = (root / "java/app/organicmaps/settings/NotesFragment.java").read_text(encoding="utf-8")
prefs = root / "res/xml/prefs_workspace.xml"
xml = prefs.read_text(encoding="utf-8")
ET.parse(prefs)
refs = set(re.findall(r"R\.string\.(es_(?:md_|ws_markdown)\w*)", fragment))
refs.update(re.findall(r"@string/(es_(?:md_|ws_markdown)\w*)", xml))
refs.update(re.findall(r"R\.string\.(es_notes?_\w*)", notes_fragment))
refs.update(re.findall(r"R\.string\.(es_notes?_\w*)", (root / "java/app/organicmaps/settings/MarkdownImages.java").read_text(encoding="utf-8")))
for locale in ("values", "values-ru"):
    strings = ET.parse(root / "res" / locale / "strings.xml").getroot()
    counts = collections.Counter(e.get("name") for e in strings.findall("string"))
    for name in sorted(refs):
        if counts[name] != 1:
            raise SystemExit(f"{locale}: expected exactly one string {name}")
print(f"Verified {len(refs)} workspace and Notes string references in English and Russian")
PY
: "${JUNIT_JAR:?Set JUNIT_JAR to JUnit 4.13.2}"
: "${HAMCREST_JAR:?Set HAMCREST_JAR to Hamcrest Core 1.3}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/empty-source"
src=android/app/src/main/java/app/organicmaps/workspace
testsrc=android/app/src/test/java/app/organicmaps/workspace
names=(WorkspaceNote WorkspaceRevision WorkspaceHistory WorkspaceMapOwnership
  RevisionStore WorkspaceReplica WorkspaceNoteSync WorkspaceNoteResolution WorkspaceDeviceRecord
  WorkspaceMarkdownFile MarkdownImportPlan MarkdownSourceEdit MarkdownQuickInsert MarkdownImageStore WorkspaceMarkdownInventory WorkspaceMarkdownProvenance WorkspaceMarkdownEdit
  WorkspaceMarkdownConflict WorkspaceMarkdownUpdate WorkspaceMarkdownUpdateJournal
  WorkspaceMarkdownPendingRecovery WorkspaceMarkdownRestore WorkspaceMarkdownMove WorkspaceMarkdownDelete)
printf 'Checking commit %s\n' "$(git rev-parse HEAD)"
javac -version
printf 'Compiling %s pure Java production classes\n' "${#names[@]}"
sources=()
for name in "${names[@]}"; do sources+=("$src/$name.java"); done
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -d "$work/classes" "${sources[@]}"
cp="$work/classes:$JUNIT_JAR:$HAMCREST_JAR"
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" -d "$work/classes" \
  "$testsrc/WorkspaceMarkdownInventoryTest.java" \
  "$testsrc/MarkdownImportPlanTest.java" \
  "$testsrc/MarkdownSourceEditTest.java" \
  "$testsrc/MarkdownQuickInsertTest.java" \
  "$testsrc/MarkdownImageStoreTest.java"
java -cp "$cp" org.junit.runner.JUnitCore \
  app.organicmaps.workspace.WorkspaceMarkdownInventoryTest \
  app.organicmaps.workspace.MarkdownImportPlanTest \
  app.organicmaps.workspace.MarkdownSourceEditTest \
  app.organicmaps.workspace.MarkdownQuickInsertTest \
  app.organicmaps.workspace.MarkdownImageStoreTest
