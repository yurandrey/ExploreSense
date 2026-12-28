#!/usr/bin/env python3
"""Check that the requested checkpoint actually ran all required app tests."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "tools/check-markdown-core.sh"
REPORTS = ROOT / "android/app/build/test-results/testWebBetaUnitTest"
SDK_REPORTS = ROOT / "android/sdk/build/test-results/testBetaUnitTest"
WORKFLOW = ROOT / ".github/workflows/android-check.yaml"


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
        "app.organicmaps.widget.AdaptiveActionRowTest",
        "app.organicmaps.backup.UserDataArchiveNotesTest",
    }


def workflow_classes():
    """Require the actual WebBeta filters, including concrete wildcard tests.
    Keep the core list independent so a removed filter cannot silently drop it.
    """
    source = WORKFLOW.read_text(encoding="utf-8")
    app, sdk = source.split(":app:testWebBetaUnitTest", 1)[1].split(":sdk:testBetaUnitTest", 1)
    sdk = sdk.split("\n          else", 1)[0]
    def classes(section, module):
        result = set()
        selectors = re.findall(r"--tests '([^']+)'", section)
        if not selectors:
            raise ValueError(f"No {module} test filters")
        test_root = ROOT / "android" / module / "src/test/java"
        for selector in selectors:
            if selector.endswith(".*"):
                package = selector[:-2]
                directory = test_root.joinpath(*package.split("."))
                matched = set()
                for path in directory.rglob("*Test.java"):
                    if re.search(r"@(?:org\\.junit\\.)?Test\\b", path.read_text(encoding="utf-8")):
                        matched.add(".".join(path.relative_to(test_root).with_suffix("").parts))
                if not matched:
                    raise ValueError(f"No concrete test files for {selector}")
                result.update(matched)
            else:
                if "*" in selector:
                    raise ValueError(f"Unsupported test selector: {selector}")
                path = test_root.joinpath(*selector.split(".")).with_suffix(".java")
                if not path.is_file():
                    raise ValueError(f"Missing test source: {selector}")
                result.add(selector)
        return result
    return expected_classes() | classes(app, "app"), classes(sdk, "sdk")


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


def self_test():
    from tempfile import TemporaryDirectory
    with TemporaryDirectory() as directory:
        reports = Path(directory)
        required = {"example.A", "example.B"}
        def write(name, cases):
            (reports / f"TEST-{name}.xml").write_text(
                "<testsuite>" + cases + "</testsuite>", encoding="utf-8")
        def rejected():
            try:
                verify(reports, required)
            except ValueError:
                return
            raise AssertionError("Incomplete or unsuccessful tests accepted")

        rejected()
        write("A", '<testcase classname="example.A" name="one"/>')
        rejected()
        write("B", '<testcase classname="example.B" name="two"><skipped/></testcase>')
        rejected()
        write("B", '<testcase classname="example.B" name="two"><failure/></testcase>')
        rejected()
        write("B", '<testcase classname="example.B" name="two"/>')
        if verify(reports, required) != 2:
            raise AssertionError("Complete successful reports rejected")
    print("Acceptance report verifier: 5 self-checks passed")


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["--self-test"]:
            self_test()
            app, sdk = workflow_classes()
            print(f"Acceptance filter inventory: {len(app)} app classes, {len(sdk)} SDK classes")
            sys.exit(0)
        if sys.argv[1:]:
            sys.exit("Usage: check_exploresense_acceptance_reports.py [--self-test]")
        app, sdk = workflow_classes()
        count = verify(REPORTS, app)
        sdk_count = verify(SDK_REPORTS, sdk)
        print(f"Verified executed Android regression reports for {count} required app classes and {sdk_count} SDK classes")
    except (OSError, ValueError, ET.ParseError) as exc:
        sys.exit(str(exc))
