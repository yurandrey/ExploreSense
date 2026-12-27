#!/usr/bin/env bash
# Standalone Java/JUnit check: no Android SDK, Gradle or APK.
# Checkpoint: reviewed joint pending journal recovery.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
: "${JUNIT_JAR:?Set JUNIT_JAR to JUnit 4.13.2}"
: "${HAMCREST_JAR:?Set HAMCREST_JAR to Hamcrest Core 1.3}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/empty-source"
src=android/app/src/main/java/app/organicmaps/workspace
testsrc=android/app/src/test/java/app/organicmaps/workspace
names=(WorkspaceNote WorkspaceRevision WorkspaceHistory WorkspaceMapOwnership
  RevisionStore WorkspaceReplica WorkspaceNoteSync WorkspaceNoteResolution WorkspaceDeviceRecord
  WorkspaceMarkdownFile WorkspaceMarkdownInventory WorkspaceMarkdownProvenance WorkspaceMarkdownEdit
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
  "$testsrc/WorkspaceMarkdownInventoryTest.java"
java -cp "$cp" org.junit.runner.JUnitCore app.organicmaps.workspace.WorkspaceMarkdownInventoryTest
