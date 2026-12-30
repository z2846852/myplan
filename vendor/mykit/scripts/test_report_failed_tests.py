from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import report_failed_tests

RESULTS = """<?xml version='1.0' encoding='UTF-8' ?>
<testsuite name="pixel2Api36" tests="3" failures="1" errors="1">
  <testcase name="passes" classname="com.kienhoang.dualsubreplay.ui.FineTest" />
  <testcase name="appWorkAroundThePageStaysWithinItsCpuBudget" classname="com.kienhoang.dualsubreplay.ui.PageCpuUseTest">
    <failure>java.lang.AssertionError: Paused used 6.4 ms of CPU a second
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)</failure>
  </testcase>
  <testcase name="crashes" classname="com.kienhoang.dualsubreplay.ui.CrashTest">
    <error message="java.lang.IllegalStateException: boom" />
  </testcase>
</testsuite>
"""


class FailedTestsTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        nested = Path(self.folder.name, "managedDevice", "debug", "pixel2Api36")
        nested.mkdir(parents=True)
        (nested / "TEST-pixel2Api36.xml").write_text(RESULTS, encoding="utf-8")
        (nested / "broken.xml").write_text("<testsuite", encoding="utf-8")

    def tearDown(self):
        self.folder.cleanup()

    def test_lists_failures_and_errors_without_stack_lines(self):
        self.assertEqual(
            report_failed_tests.failed_tests([self.folder.name]),
            [
                ("CrashTest.crashes", "java.lang.IllegalStateException: boom"),
                (
                    "PageCpuUseTest.appWorkAroundThePageStaysWithinItsCpuBudget",
                    "java.lang.AssertionError: Paused used 6.4 ms of CPU a second",
                ),
            ],
        )

    def test_summary_names_each_failed_test(self):
        markdown = report_failed_tests.summary_markdown(
            "Device tests", report_failed_tests.failed_tests([self.folder.name])
        )
        self.assertIn("### Device tests: 2 failed", markdown)
        self.assertIn("- **CrashTest.crashes**", markdown)
        self.assertIn("Paused used 6.4 ms", markdown)
        self.assertNotIn("Assert.java", markdown)

    def test_absent_evidence_cannot_be_printed_as_success(self):
        self.assertIn("not verified", report_failed_tests.summary_markdown("Device tests", []))

    def test_cli_exits_distinguish_observed_failure_pass_and_incomplete(self):
        from contextlib import redirect_stdout
        import io
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as temp, patch.dict("os.environ", {"GITHUB_STEP_SUMMARY":""}):
            path=Path(temp)/"result.xml"
            def call(*args):
                out=io.StringIO()
                with redirect_stdout(out):
                    code=report_failed_tests.main([temp,*args])
                return code, out.getvalue()
            self.assertEqual(call()[0],2)
            path.write_text("<invalid")
            self.assertEqual(call()[0],2)
            path.write_text('<testsuite name="required"><testcase name="x"/></testsuite>')
            self.assertEqual(call("--require-suite","required")[0],0)
            self.assertEqual(call("--require-suite","different")[0],2)
            path.write_text('<testsuites><testsuite name="required"><testcase name="x"/></testsuite><testsuite name="device"><testcase name="y"><skipped/></testcase></testsuite></testsuites>')
            self.assertEqual(call()[0],2)
            self.assertEqual(call("--optional-skipped-suite","device")[0],0)
            self.assertEqual(call("--require-suite","device","--optional-skipped-suite","device")[0],2)
            path.write_text('<testsuite name="required"><testcase name="x"><error/></testcase></testsuite>')
            self.assertEqual(call()[0],1)
            self.assertEqual(call("--flaky")[0],0)
            path.write_text('<testsuite name="required" tests="2" errors="1"><testcase name="ok"/></testsuite>')
            self.assertEqual(call()[0],2)

    def test_nested_and_skipped_declarations_must_reconcile(self):
        from contextlib import redirect_stdout
        from io import StringIO
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as td, patch.dict("os.environ", {"GITHUB_STEP_SUMMARY":""}):
            p=Path(td)/"result.xml"
            def inspect(xml, *args):
                p.write_text(xml,encoding="utf-8")
                out=StringIO()
                with redirect_stdout(out):
                    status=report_failed_tests.main([str(p),*args])
                return status,out.getvalue()
            good='<testsuite name="done" tests="1"><testcase name="ok"/></testsuite>'
            partial=f'<testsuites tests="2" failures="1" errors="0">{good}</testsuites>'
            code,msg=inspect(partial)
            self.assertEqual(code,2)
            self.assertIn("Inconsistent failures count",msg)
            self.assertEqual(inspect(f'<testsuites tests="1" failures="0">{good}</testsuites>')[0],0)
            code,msg=inspect('<testsuite tests="1" skipped="1"><testcase name="ok"/></testsuite>')
            self.assertEqual(code,2)
            self.assertIn("Inconsistent skipped count",msg)
            skipped='<testsuite name="device" tests="1"><testcase name="pending"><skipped/></testcase></testsuite>'
            complete=f'<testsuites tests="2" skipped="1"><testsuite name="group">{good}{skipped}</testsuite></testsuites>'
            self.assertEqual(inspect(complete,"--optional-skipped-suite","device")[0],0)
            self.assertEqual(inspect(complete.replace('skipped="1"','skipped="0"',1),"--optional-skipped-suite","device")[0],2)
            disabled='<testsuite name="device" tests="1" disabled="1" skipped="0"><testcase name="later" status="notrun"/></testsuite>'
            self.assertEqual(inspect(f'<testsuites tests="2">{good}{disabled}</testsuites>',"--optional-skipped-suite","device")[0],0)

    def test_annotation_escapes_new_lines(self):
        self.assertEqual(
            report_failed_tests.annotation("A.b", "first\nsecond 100%"),
            "::error title=Test failed::A.b: first%0Asecond 100%25",
        )

    def test_flaky_tests_are_warnings(self):
        self.assertEqual(
            report_failed_tests.annotation("A.b", "boom", "warning", "Passed on retry"),
            "::warning title=Passed on retry::A.b: boom",
        )


if __name__ == "__main__":
    unittest.main()
