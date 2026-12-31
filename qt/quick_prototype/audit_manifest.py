#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fail closed on unexpected permissions in an isolated Qt Android fixture."""
import re
import sys
import xml.etree.ElementTree as ET

PACKAGE = "org.exploresense.quickprototype"
PRIVATE = PACKAGE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
ANDROID = "{http://schemas.android.com/apk/res/android}"

def check(xml, dump, package=PACKAGE):
    private = package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    root = ET.fromstring(xml)
    if root.tag != "manifest" or root.get("package") != package:
        raise ValueError("Unexpected manifest package")
    declarations = {}
    requested = set()
    for node in root:
        tag = node.tag
        name = node.get(ANDROID + "name")
        if tag.startswith("uses-permission"):
            if name != private:
                raise ValueError(f"Unexpected requested permission: {name!r}")
            requested.add(name)
        if tag == "permission":
            if name != private or name in declarations:
                raise ValueError(f"Unexpected permission declaration: {name!r}")
            protection = node.get(ANDROID + "protectionLevel", "")
            if protection not in ("signature", "0x2", "0x00000002", "2"):
                raise ValueError(f"Private permission not signature-only: {protection!r}")
            declarations[name] = protection
    if requested - declarations.keys():
        raise ValueError("Private permission requested without verified declaration")
    # Cross-check aapt's independent view; reject unknown formats and names.
    listed = set()
    for line in dump.splitlines():
        line = line.strip()
        if line.startswith("uses-permission"):
            match = re.search(r"name='([^']+)'", line)
            if not match:
                raise ValueError(f"Unrecognized aapt permission output: {line}")
            listed.add(match.group(1))
    if listed != requested:
        raise ValueError(f"Permission audit disagreement: XML={requested}, aapt={listed}")
    print("Manifest audit PASS: no Android platform permissions; optional app-private signature receiver only")

def selftest():
    head = f'<manifest xmlns:android="{ANDROID[1:-1]}" package="{PACKAGE}">'
    def xml(body): return head + body + "</manifest>"
    good = f'<permission android:name="{PRIVATE}" android:protectionLevel="signature"/><uses-permission android:name="{PRIVATE}"/>'
    check(xml(""), "")
    check(xml(good), f"uses-permission: name='{PRIVATE}'")
    for body, dump in [(good.replace("signature","normal"),f"uses-permission: name='{PRIVATE}'"), ('<uses-permission android:name="android.permission.INTERNET"/>',"uses-permission: name='android.permission.INTERNET'"), (good,""), (f'<uses-permission android:name="{PRIVATE}"/>',f"uses-permission: name='{PRIVATE}'")]:
        try: check(xml(body), dump)
        except ValueError: pass
        else: raise AssertionError("Bad manifest accepted")
    print("Manifest audit self-test PASS")

if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        selftest()
    else:
        with open(sys.argv[1], encoding="utf-8") as xml, open(sys.argv[2], encoding="utf-8") as dump:
            package = sys.argv[3] if len(sys.argv) == 4 else PACKAGE
            if package not in (PACKAGE, "org.exploresense.quickmap"):
                raise ValueError("Unexpected audit package selector")
            check(xml.read(), dump.read(), package)
