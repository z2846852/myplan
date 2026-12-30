#!/usr/bin/env python3
"""
List failed tests from JUnit XML results in the CI job summary.

Since AGP 9.4 the managed-device test task only says "There were failing tests", so the failing
names were only in the report artifact (owner request 2026-10-27). This prints each failed test
with the first lines of its error to the log, as a GitHub error annotation, and to the summary.
"""

import argparse
import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

MESSAGE_LINES = 3
MESSAGE_CHARS = 600


def short_message(text: str) -> str:
    lines = [line.strip() for line in (text or "").strip().splitlines() if line.strip()]
    kept = [line for line in lines if not line.startswith(("at ", "..."))][:MESSAGE_LINES]
    message = "\n".join(kept)
    return message if len(message) <= MESSAGE_CHARS else message[: MESSAGE_CHARS - 1] + "…"


def inspect_results(result_dirs, required_suites=(), optional_skipped_suites=()):
    """Read JUnit cases once, keeping lack of evidence distinct from success."""
    counts = dict(passed=0, failed=0, skipped=0, total=0, xml_files=0, malformed=0)
    failures, problems, seen_suites = [], [], set()
    optional = set(optional_skipped_suites)
    paths = set()
    for raw in result_dirs:
        directory = Path(raw)
        if directory.is_file():
            paths.add(directory.resolve())
        elif directory.is_dir():
            matches = {p.resolve() for p in directory.rglob("*.xml")}
            if not matches:
                problems.append(f"No XML results in {directory.name or raw}")
            paths.update(matches)
        else:
            problems.append(f"Missing results location: {directory.name or raw}")
    def visit(suite):
        name = suite.get("name", "")
        cases = suite.findall("testcase")
        nested = [child for child in suite if child.tag in ("testsuite", "testsuites")]
        observed = dict(tests=len(cases), failures=0, errors=0, skipped=0, suppressed=0)
        if cases:
            seen_suites.add(name)
        if not cases and not nested:
            problems.append(f"Empty suite: {name or '(unnamed)'}")
        for case in cases:
            counts["total"] += 1
            observed["failures"] += int(case.find("failure") is not None)
            observed["errors"] += int(case.find("error") is not None)
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                counts["failed"] += 1
                failures.append({"class":case.get("classname", ""), "name":case.get("name", ""),
                                 "message":(problem.get("message") or problem.text or "")[:1000]})
            elif case.find("skipped") is not None or case.get("status", "").lower() in ("notrun", "disabled", "skipped"):
                counts["skipped"] += 1
                observed["skipped"] += 1
                if case.find("skipped") is None and case.get("status", "").lower() in ("notrun", "disabled"):
                    observed["suppressed"] += 1
                if name not in optional or name in required_suites:
                    problems.append(f"Unverified skipped case(s): {name or '(unnamed)'}")
            else:
                counts["passed"] += 1
        for child in nested:
            child_counts = visit(child)
            for field in observed:
                observed[field] += child_counts[field]
        # A green leaf cannot prove the parent report is complete. Compare the
        # declared counters to observations in the whole subtree, not only leaves.
        for field in ("tests", "failures", "errors", "skipped"):
            if field not in suite.attrib:
                continue
            value = observed[field]
            accepted = {value}
            # Some JUnit writers report disabled/notrun cases separately from
            # skipped; allow that convention only when the disabled count agrees.
            if field == "skipped" and suite.get("disabled") == str(observed["suppressed"]):
                accepted.add(value - observed["suppressed"])
            if suite.get(field, "").strip() not in {str(n) for n in accepted}:
                problems.append(f"Inconsistent {field} count: {name or '(unnamed)'}")
        return observed

    for path in sorted(paths):
        try:
            root = ET.parse(path).getroot()
        except (OSError, ET.ParseError):
            counts["malformed"] += 1
            problems.append(f"Unreadable results: {path.name}")
            continue
        if root.tag not in ("testsuite", "testsuites"):
            problems.append(f"Not JUnit results: {path.name}")
            continue
        counts["xml_files"] += 1
        visit(root)
    problems.extend(f"Missing required suite: {name}" for name in sorted(set(required_suites)-seen_suites))
    if not counts["total"]:
        problems.append("No JUnit cases reported")
    return counts, failures, sorted(set(problems))

def pairs(details):
    return sorted({((f["class"].rsplit(".", 1)[-1] + "." if f["class"] else "") + f["name"],
                    short_message(f["message"])) for f in details})

def failed_tests(result_dirs):
    """Compatibility API for callers displaying individual failing names only."""
    return pairs(inspect_results(result_dirs)[1])

def summary_markdown(title: str, failures, counts=None, problems=()) -> str:
    if not failures:
        if counts and counts["passed"] and not problems:
            return f"### {title}\nObserved {counts['passed']} passed, {counts['skipped']} skipped, 0 failed.\n"
        return f"### {title}: not verified\n" + "\n".join("- " + p for p in problems or ["No execution evidence supplied"]) + "\n"
    parts = [f"### {title}: {len(failures)} failed\n"]
    for name, message in failures:
        parts.append(f"- **{name}**\n")
        if message:
            parts.append("  ```\n" + "\n".join("  " + line for line in message.splitlines()) + "\n  ```\n")
    if problems:
        parts.append("\nIncomplete evidence: " + "; ".join(problems) + "\n")
    return "".join(parts)


def annotation(name: str, message: str, level: str = "error", label: str = "Test failed") -> str:
    # GitHub workflow commands need %, CR and LF escaped.
    text = f"{name}: {message}" if message else name
    text = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return f"::{level} title={label}::{text}"


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("result_dirs", nargs="+", help="Folders holding JUnit XML results")
    parser.add_argument("--title", default="Failed tests")
    # Tests that failed once and then passed on CI's retry are flaky, not failed: a warning.
    parser.add_argument("--flaky", action="store_true", help="Annotate as warnings for tests that passed on retry")
    parser.add_argument("--require-suite", action="append", default=[], help="Required JUnit testsuite name; repeatable")
    parser.add_argument("--optional-skipped-suite", action="append", default=[], help="Explicitly allow skips in this optional suite")
    args = parser.parse_args(argv)

    counts, details, problems = inspect_results(args.result_dirs, args.require_suite, args.optional_skipped_suite)
    failures = pairs(details)
    for name, message in failures:
        print(annotation(name, message, "warning", "Passed on retry") if args.flaky else annotation(name, message))
    markdown = summary_markdown(args.title, failures, counts, problems)
    print(markdown)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as summary:
            summary.write(markdown)
    if failures and not args.flaky:
        return 1
    return 2 if problems or (not counts["passed"] and not failures) else 0


if __name__ == "__main__":
    sys.exit(main())
