#!/usr/bin/env python3
"""Check that the requested checkpoint actually ran all required app tests."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "tools/check-markdown-core.sh"
REPORTS = ROOT / "android/app/build/test-results/testWebBetaUnitTest"


def expected_classes():
    # The standalone JUnit runner is the authoritative list of core regressions.
    runner = CORE.read_text(encoding="utf-8").split("org.junit.runner.JUnitCore", 1)[1]
    core = set(re.findall(r"app\.organicmaps\.workspace\.\w+Test\b", runner))
    if not core:
        raise ValueError("No standalone core tests found")
    return core | {
        "app.organicmaps.workspace.SafWorkspaceCursorTest",
        "app.organicmaps.routing.MixedRouteLibraryTest",
        "app.organicmaps.settings.NotesStoreTest",
        "app.organicmaps.backup.UserDataArchiveNotesTest",
    }


def verify(reports, required):
    seen = set()
    for path in sorted(reports.glob("TEST-*.xml")):
        suite = ET.parse(path).getroot()
        for case in suite.iter("testcase"):
            name = case.get("classname")
            if name in required:
                if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                    raise ValueError(f"Unsuccessful required test: {name}.{case.get('name')}")
                seen.add(name)
    missing = required - seen
    if missing:
        raise ValueError("Missing required test reports: " + ", ".join(sorted(missing)))
    return len(seen)


if __name__ == "__main__":
    try:
        count = verify(REPORTS, expected_classes())
        print(f"Verified executed Android regression reports for {count} required classes")
    except (OSError, ValueError, ET.ParseError) as exc:
        sys.exit(str(exc))
