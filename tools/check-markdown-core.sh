#!/usr/bin/env bash
# Standalone Java/JUnit check: no Android SDK, Gradle or APK.
# Checkpoint: private revision publication fault recovery.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
python3 tools/unix/check_exploresense_acceptance_reports.py --self-test
python3 tools/unix/check_exploresense_ui.py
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
refs.update(re.findall(r"R\.string\.(es_ws_image_sync_\w*)", fragment))
refs.update(re.findall(r"R\.string\.(es_notes?_\w*)", notes_fragment))
refs.update(re.findall(r"R\.string\.(es_notes?_\w*)", (root / "java/app/organicmaps/settings/MarkdownImages.java").read_text(encoding="utf-8")))
refs.update(re.findall(r"R\.string\.(es_notes?_\w*)", (root / "java/app/organicmaps/settings/MarkdownPreview.java").read_text(encoding="utf-8")))
refs.update(re.findall(r"R\.string\.(es_notes_map_\w*)", (root / "java/app/organicmaps/MwmActivity.java").read_text(encoding="utf-8")))
refs.update(re.findall(r"R\.string\.(es_notes_map_\w*)", (root / "java/app/organicmaps/widget/placepage/EditBookmarkFragment.java").read_text(encoding="utf-8")))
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
: "${COMMONMARK_JAR:?Set COMMONMARK_JAR to CommonMark 0.13.0}"
: "${COMMONMARK_TABLES_JAR:?Set COMMONMARK_TABLES_JAR to CommonMark GFM Tables 0.13.0}"
: "${COMMONMARK_STRIKE_JAR:?Set COMMONMARK_STRIKE_JAR to CommonMark GFM Strikethrough 0.13.0}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/empty-source"
src=android/app/src/main/java/app/organicmaps/workspace
testsrc=android/app/src/test/java/app/organicmaps/workspace
names=(WorkspaceNote WorkspaceRevision WorkspaceHistory WorkspaceMapOwnership
  RevisionStore PrivateRevisionStore WorkspaceReplica WorkspaceNoteSync WorkspaceNoteResolution WorkspaceDeviceRecord
  WorkspaceMarkdownFile MarkdownImportPlan MarkdownSourceEdit MarkdownQuickInsert MarkdownImageStore MarkdownAttachmentArchive MarkdownPortableZip MarkdownFolderImages WorkspaceImageSync MarkdownTasks MarkdownDraftStore MarkdownEditHistory MarkdownInlineStyles MarkdownInlineBlocks MarkdownNoteLinks MarkdownMapLinks MarkdownNoteSearch MarkdownCallouts MarkdownCodeHighlight WorkspaceMarkdownInventory WorkspaceMarkdownProvenance WorkspaceMarkdownEdit
  WorkspaceMarkdownConflict WorkspaceMarkdownUpdate WorkspaceMarkdownUpdateJournal
  WorkspaceMarkdownPendingRecovery WorkspaceMarkdownRestore WorkspaceMarkdownMove WorkspaceMarkdownDelete)
printf 'Checking commit %s\n' "$(git rev-parse HEAD)"
javac -version
printf 'Compiling %s pure Java production classes\n' "${#names[@]}"
sources=()
for name in "${names[@]}"; do sources+=("$src/$name.java"); done
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$COMMONMARK_JAR:$COMMONMARK_TABLES_JAR:$COMMONMARK_STRIKE_JAR" -d "$work/classes" "${sources[@]}"
cp="$work/classes:$JUNIT_JAR:$HAMCREST_JAR:$COMMONMARK_JAR:$COMMONMARK_TABLES_JAR:$COMMONMARK_STRIKE_JAR"
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" -d "$work/classes" \
  "$testsrc/WorkspaceMarkdownInventoryTest.java" \
  "$testsrc/MarkdownImportPlanTest.java" \
  "$testsrc/MarkdownSourceEditTest.java" \
  "$testsrc/MarkdownQuickInsertTest.java" \
  "$testsrc/MarkdownImageStoreTest.java" \
  "$testsrc/MarkdownTasksTest.java" \
  "$testsrc/MarkdownEditHistoryTest.java" \
  "$testsrc/MarkdownInlineStylesTest.java" \
  "$testsrc/MarkdownNoteLinksTest.java" \
  "$testsrc/MarkdownCalloutsTest.java" \
  "$testsrc/MarkdownCodeHighlightTest.java" \
  "$testsrc/MarkdownAttachmentArchiveTest.java" \
  "$testsrc/WorkspaceImageSyncTest.java" \
  "$testsrc/MarkdownPortableZipTest.java" \
  "$testsrc/MarkdownFolderImagesTest.java" \
  "$testsrc/MarkdownNoteSearchTest.java" \
  "$testsrc/MarkdownMapLinksTest.java" \
  "$testsrc/MarkdownInlineBlocksTest.java" \
  "$testsrc/PrivateRevisionStoreTest.java" \
  "$testsrc/MarkdownDraftStoreTest.java"
java -cp "$cp" org.junit.runner.JUnitCore \
  app.organicmaps.workspace.WorkspaceMarkdownInventoryTest \
  app.organicmaps.workspace.MarkdownImportPlanTest \
  app.organicmaps.workspace.MarkdownSourceEditTest \
  app.organicmaps.workspace.MarkdownQuickInsertTest \
  app.organicmaps.workspace.MarkdownImageStoreTest \
  app.organicmaps.workspace.MarkdownTasksTest \
  app.organicmaps.workspace.MarkdownEditHistoryTest \
  app.organicmaps.workspace.MarkdownInlineStylesTest \
  app.organicmaps.workspace.MarkdownNoteLinksTest \
  app.organicmaps.workspace.MarkdownCalloutsTest \
  app.organicmaps.workspace.MarkdownCodeHighlightTest \
  app.organicmaps.workspace.MarkdownAttachmentArchiveTest \
  app.organicmaps.workspace.WorkspaceImageSyncTest \
  app.organicmaps.workspace.MarkdownPortableZipTest \
  app.organicmaps.workspace.MarkdownFolderImagesTest \
  app.organicmaps.workspace.MarkdownNoteSearchTest \
  app.organicmaps.workspace.MarkdownMapLinksTest \
  app.organicmaps.workspace.MarkdownInlineBlocksTest \
  app.organicmaps.workspace.PrivateRevisionStoreTest \
  app.organicmaps.workspace.MarkdownDraftStoreTest

# Verify the same canonical ESR1 fixtures as the portable native revision test.
javac -encoding UTF-8 -Xlint:all -Werror -sourcepath "$work/empty-source" -cp "$cp" -d "$work/classes" "$testsrc/WorkspaceRevisionFixtureTest.java"
java -cp "$cp" org.junit.runner.JUnitCore app.organicmaps.workspace.WorkspaceRevisionFixtureTest
