#!/usr/bin/env python3
"""Produce a machine-readable, source-bound summary of local JUnit XML.
No results is not a pass. A CI failure remains failure even when some tests passed.
"""
import argparse, json, os
from report_failed_tests import inspect_results
from pathlib import Path

def collect(dirs):
    counts, failures, _ = inspect_results(dirs)
    return counts, failures

def main():
    p=argparse.ArgumentParser()
    p.add_argument("dirs",nargs="+")
    p.add_argument("--output",required=True)
    p.add_argument("--step-outcome",choices=("success","failure","cancelled","skipped","unknown"),default="unknown")
    p.add_argument("--require-suite", action="append", default=[])
    p.add_argument("--optional-skipped-suite", action="append", default=[])
    a=p.parse_args()
    counts, failures, problems=inspect_results(a.dirs, a.require_suite, a.optional_skipped_suite)
    status = ("failure" if a.step_outcome=="failure" or counts["failed"] else
              "passed" if a.step_outcome=="success" and counts["passed"] and not problems else
              "not_verified")
    result=dict(schema_version=1, source_commit=os.getenv("GITHUB_SHA",""), run_id=os.getenv("GITHUB_RUN_ID",""),
                step_outcome=a.step_outcome,status=status,counts=counts,failures=failures,evidence_problems=problems)
    path=Path(a.output);path.parent.mkdir(parents=True,exist_ok=True)
    path.write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print(json.dumps(result,ensure_ascii=False))
if __name__=="__main__":main()
