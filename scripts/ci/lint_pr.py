#!/usr/bin/env python3
"""PR-scoped Java lint for distant-horizons-core.

Only Java files changed by the pull request are checked with Checkstyle, and
only diagnostics on lines added or modified by the PR are reported.
"""
from __future__ import annotations

import os
import pathlib
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
HUNK_RE = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")


class LintError(Exception):
    pass


def changed_lines(base, head):
    """Map repo-relative paths to the new-file line ranges changed in base..head."""
    proc = subprocess.run(
        ["git", "diff", "--unified=0", "--no-color", "--no-ext-diff",
         "--diff-filter=ACMR", base, head],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        raise LintError("git diff failed: " + (proc.stderr or proc.stdout).strip())
    ranges = {}
    current = None
    in_hunk = False
    for line in proc.stdout.splitlines():
        if line.startswith("diff --git "):
            current = None
            in_hunk = False
            continue
        if not in_hunk:
            if line.startswith("+++ "):
                path = line[4:]
                if path == "/dev/null":
                    current = None
                else:
                    if path.startswith("b/"):
                        path = path[2:]
                    current = path
                    ranges.setdefault(path, [])
                continue
            if line.startswith("@@ "):
                in_hunk = True
        if line.startswith("@@ ") and current is not None:
            match = HUNK_RE.match(line)
            if match:
                start = int(match.group(1))
                count = int(match.group(2)) if match.group(2) is not None else 1
                if count > 0:
                    ranges[current].append((start, start + count - 1))
    return ranges


def find_java():
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        exe = "java.exe" if os.name == "nt" else "java"
        candidate = pathlib.Path(java_home) / "bin" / exe
        if candidate.is_file():
            return str(candidate)
    java = shutil.which("java")
    if java:
        return java
    raise LintError("java not found; set JAVA_HOME or add java to PATH")


def escape_command(text):
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def run_checkstyle(java_changes):
    jar = os.environ.get("CHECKSTYLE_JAR")
    if not jar:
        raise LintError("CHECKSTYLE_JAR is not set (needed for changed Java files)")
    jar_path = pathlib.Path(jar)
    if not jar_path.is_file():
        raise LintError("CHECKSTYLE_JAR does not exist: " + jar)
    config = ROOT / "config/checkstyle.xml"
    if not config.is_file():
        raise LintError("missing Checkstyle config: " + str(config))
    java = find_java()
    rel_paths = sorted(java_changes)
    for rel in rel_paths:
        if not (ROOT / rel).is_file():
            raise LintError("changed Java file not found in checkout: " + rel)
    proc = subprocess.run(
        [java, "-jar", str(jar_path), "-c", str(config), "-f", "xml", *rel_paths],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    # Checkstyle exits with the number of violations (capped at 255), so a
    # non-zero exit is expected whenever there are findings.
    try:
        xml_root = ET.fromstring(proc.stdout)
    except ET.ParseError as exc:
        raise LintError(
            "Checkstyle failed (exit %d): %s\n%s"
            % (proc.returncode, exc, (proc.stderr or proc.stdout).strip()[-2000:])
        )
    findings = []
    for file_el in xml_root.findall("file"):
        name = file_el.get("name") or ""
        path = pathlib.Path(name)
        if not path.is_absolute():
            path = ROOT / path
        try:
            rel = path.resolve().relative_to(ROOT.resolve()).as_posix()
        except ValueError:
            continue
        ranges = java_changes.get(rel)
        if ranges is None:
            continue
        for err in file_el.findall("error"):
            try:
                line = int(err.get("line") or 0)
            except ValueError:
                line = 0
            if line != 0 and not any(start <= line <= end for start, end in ranges):
                continue
            findings.append((
                rel,
                line,
                err.get("column") or "1",
                err.get("message") or "",
                err.get("source") or "",
            ))
    return rel_paths, findings


def main():
    base = os.environ.get("PR_BASE_SHA", "").strip()
    head = os.environ.get("PR_HEAD_SHA", "").strip()
    if not base or not head:
        print("PR lint: PR_BASE_SHA and PR_HEAD_SHA must be set", file=sys.stderr)
        return 1
    try:
        changed = changed_lines(base, head)
        java_changes = {
            rel: ranges for rel, ranges in changed.items()
            if rel.endswith(".java") and ranges
        }
        if not java_changes:
            print("PR lint: no changed Java files (%s..%s)" % (base[:9], head[:9]))
            return 0
        checked_java, findings = run_checkstyle(java_changes)
        for rel, line, column, message, source in findings:
            label = source.rsplit(".", 1)[-1] if source else "checkstyle"
            if label.endswith("Check"):
                label = label[:-5]
            if line > 0:
                print("::error file=%s,line=%d,col=%s::%s [%s]" % (
                    rel, line, column, escape_command(message), label))
            print("%s:%d:%s: %s [%s]" % (rel, line, column, message, label))
        if findings:
            print("PR lint: FAILED (%d issue(s); %d Java file(s) checked on changed lines)"
                  % (len(findings), len(checked_java)))
            return 1
        print("PR lint: ok (%d Java file(s) checked on changed lines)" % len(checked_java))
        return 0
    except LintError as exc:
        print("PR lint: error: " + str(exc), file=sys.stderr)
        return 1
    except (OSError, UnicodeDecodeError, subprocess.SubprocessError) as exc:
        print("PR lint: error: " + str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
