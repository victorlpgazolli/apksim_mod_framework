#!/usr/bin/env python3
"""Scan Kotlin stub and system hook sources and emit index JSON + stub manifests."""

from __future__ import annotations

import json
import os
import re
import sys
from collections import defaultdict
from pathlib import Path
from xml.sax.saxutils import escape

PACKAGE_RE = re.compile(r"^\s*package\s+([a-zA-Z_][\w.]*)", re.MULTILINE)
BIND_ACTION_RE = re.compile(r"@BindAction\s*\((.*?)\)", re.DOTALL)
SYSTEM_SERVICE_RE = re.compile(
    r'@SystemService\s*\(\s*(?:value\s*=\s*)?"([^"]+)"\s*\)', re.DOTALL
)
STRING_LITERAL_RE = re.compile(r'"([^"]+)"')
CLASS_RE = re.compile(
    r"\b(?:open\s+|abstract\s+|final\s+|internal\s+|public\s+|data\s+)*class\s+([A-Za-z_]\w*)"
)


def extract_classes_with_annotations(source: str) -> tuple[str, list[dict]]:
    pkg_match = PACKAGE_RE.search(source)
    package_name = pkg_match.group(1) if pkg_match else ""

    results: list[dict] = []
    # Match optional annotation block immediately preceding a class declaration.
    class_matches = list(CLASS_RE.finditer(source))
    prev_end = 0
    for m in class_matches:
        simple_name = m.group(1)
        class_start = m.start()
        header = source[prev_end:class_start]

        actions: list[str] = []
        for bm in BIND_ACTION_RE.finditer(header):
            for sm in STRING_LITERAL_RE.finditer(bm.group(1)):
                action = sm.group(1)
                if action not in actions:
                    actions.append(action)

        service_names: list[str] = []
        for ssm in SYSTEM_SERVICE_RE.finditer(header):
            svc = ssm.group(1)
            if svc not in service_names:
                service_names.append(svc)

        if actions or service_names:
            results.append(
                {
                    "packageName": package_name,
                    "simpleName": simple_name,
                    "className": f"{package_name}.{simple_name}" if package_name else simple_name,
                    "actions": actions,
                    "serviceNames": service_names,
                }
            )
            prev_end = m.end()

    return package_name, results


def build_manifest(package_name: str, stubs: list[dict]) -> str:
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    package="{escape(package_name)}"',
        '    android:versionCode="1"',
        '    android:versionName="1.0-stub">',
        "",
        '    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34" />',
        "",
        f'    <application android:label="{escape(package_name)}">',
        '        <meta-data android:name="com.apksim.stub" android:value="true" />',
    ]

    for stub in stubs:
        class_name = stub["className"]
        if class_name.startswith(package_name + "."):
            service_name = "." + class_name[len(package_name) + 1 :]
        else:
            service_name = class_name

        actions = stub.get("actions", [])
        if actions:
            lines.append(
                f'        <service android:name="{escape(service_name)}" android:exported="true">'
            )
            for action in actions:
                lines.append("            <intent-filter>")
                lines.append(f'                <action android:name="{escape(action)}" />')
                lines.append("            </intent-filter>")
            lines.append("        </service>")
        else:
            lines.append(
                f'        <service android:name="{escape(service_name)}" android:exported="true" />'
            )

    lines.append("    </application>")
    lines.append("</manifest>")
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    if len(sys.argv) != 5:
        print(
            "Usage: generate_index.py <stubs_dir> <system_dir> <output_json> <output_manifests_dir>",
            file=sys.stderr,
        )
        return 1

    stubs_dir = Path(sys.argv[1])
    system_dir = Path(sys.argv[2])
    output_json = Path(sys.argv[3])
    output_manifests_dir = Path(sys.argv[4])

    bind_stubs: list[dict] = []
    system_hooks: list[dict] = []

    if stubs_dir.is_dir():
        for kt_file in sorted(stubs_dir.rglob("*.kt")):
            source = kt_file.read_text(encoding="utf-8")
            _, entries = extract_classes_with_annotations(source)
            for entry in entries:
                if entry["actions"]:
                    bind_stubs.append(
                        {
                            "className": entry["className"],
                            "packageName": entry["packageName"],
                            "actions": entry["actions"],
                        }
                    )

    if system_dir.is_dir():
        for kt_file in sorted(system_dir.rglob("*.kt")):
            source = kt_file.read_text(encoding="utf-8")
            _, entries = extract_classes_with_annotations(source)
            for entry in entries:
                for svc in entry["serviceNames"]:
                    system_hooks.append(
                        {
                            "className": entry["className"],
                            "serviceName": svc,
                        }
                    )

    # Also allow @SystemService inside stubs_dir and @BindAction inside system_dir if present.
    if stubs_dir.is_dir():
        for kt_file in sorted(stubs_dir.rglob("*.kt")):
            source = kt_file.read_text(encoding="utf-8")
            _, entries = extract_classes_with_annotations(source)
            for entry in entries:
                for svc in entry["serviceNames"]:
                    item = {"className": entry["className"], "serviceName": svc}
                    if item not in system_hooks:
                        system_hooks.append(item)

    if system_dir.is_dir():
        for kt_file in sorted(system_dir.rglob("*.kt")):
            source = kt_file.read_text(encoding="utf-8")
            _, entries = extract_classes_with_annotations(source)
            for entry in entries:
                if entry["actions"]:
                    item = {
                        "className": entry["className"],
                        "packageName": entry["packageName"],
                        "actions": entry["actions"],
                    }
                    if item not in bind_stubs:
                        bind_stubs.append(item)

    index = {
        "bindStubs": bind_stubs,
        "systemHooks": system_hooks,
    }

    output_json.parent.mkdir(parents=True, exist_ok=True)
    output_json.write_text(json.dumps(index, indent=2) + "\n", encoding="utf-8")

    output_manifests_dir.mkdir(parents=True, exist_ok=True)
    grouped: dict[str, list[dict]] = defaultdict(list)
    for stub in bind_stubs:
        pkg = stub["packageName"]
        if pkg:
            grouped[pkg].append(stub)

    packages = sorted(grouped.keys())
    for pkg in packages:
        pkg_dir = output_manifests_dir / pkg
        pkg_dir.mkdir(parents=True, exist_ok=True)
        manifest_path = pkg_dir / "AndroidManifest.xml"
        manifest_path.write_text(build_manifest(pkg, grouped[pkg]), encoding="utf-8")

    packages_txt = output_manifests_dir / "packages.txt"
    packages_txt.write_text(
        ("\n".join(packages) + "\n") if packages else "",
        encoding="utf-8",
    )

    for pkg in packages:
        print(pkg)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
