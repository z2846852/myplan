import tempfile, unittest
from pathlib import Path
from test_report import collect
class ReportTest(unittest.TestCase):
    def test_distinguishes_skips_errors_and_malformed(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)
            (p/"a.xml").write_text('<testsuite><testcase name="p"/><testcase name="s"><skipped/></testcase><testcase name="f"><failure/></testcase><testcase name="e"><error message="x"/></testcase></testsuite>')
            (p/"b.xml").write_text("<broken")
            c,f=collect([d,d])
            self.assertEqual((c["passed"],c["skipped"],c["failed"],c["malformed"],c["total"]),(1,1,2,1,4))
            self.assertEqual(len(f),2)
    def test_empty(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(collect([d])[0]["total"],0)
    def test_cli_evidence_is_bound_to_real_step_and_declared_suites(self):
        import subprocess, sys, json
        with tempfile.TemporaryDirectory() as d:
            p=Path(d); report=p/"report.json"; result=p/"result.xml"
            def status(outcome,*args):
                subprocess.run([sys.executable,str(Path(__file__).with_name("test_report.py")),d,"--output",str(report),"--step-outcome",outcome,*args],check=True,capture_output=True)
                return json.loads(report.read_text(encoding="utf-8"))["status"]
            result.write_text('<testsuite name="actual"><testcase name="ok"/></testsuite>')
            self.assertEqual(status("success","--require-suite","actual"),"passed")
            for value in ("unknown","cancelled","skipped"):
                self.assertEqual(status(value),"not_verified")
            self.assertEqual(status("failure"),"failure")
            self.assertEqual(status("success","--require-suite","missing"),"not_verified")
            result.write_text('<testsuite name="actual"><testcase name="ok"/><testcase name="b"><skipped/></testcase></testsuite>')
            self.assertEqual(status("success"),"not_verified")
            self.assertEqual(status("success","--optional-skipped-suite","actual"),"passed")
            result.write_text('<testsuites tests="2" failures="1"><testsuite name="ok" tests="1"><testcase name="ok"/></testsuite></testsuites>')
            self.assertEqual(status("success"),"not_verified")
            result.write_text('<testsuite tests="1" skipped="1"><testcase name="ok"/></testsuite>')
            self.assertEqual(status("success"),"not_verified")
            result.write_text("bad")
            self.assertEqual(status("success"),"not_verified")
if __name__=="__main__":unittest.main()
