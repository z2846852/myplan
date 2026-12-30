"""Exercise the same CLI as hosts, including wrong code that the old literal check accepted."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT=Path(__file__).resolve().parent
UPDATER='''class UpdateManager { fun recordInstalledVersion () = store.observe()
    fun versionSummary (): String = store.summary()
    fun display() { show(versionSummary ()) }
}'''
HOST='''class Host { override fun onCreate(state: Bundle?) {
        if (state==null) { setup() }
        updater.recordInstalledVersion ()
    }
    fun about() = label(updater.versionSummary ())
}'''

def run_check(updater, host):
    with tempfile.TemporaryDirectory() as td:
        u,h=(Path(td)/n for n in ("Updater.kt","Activity.kt"))
        u.write_text(updater,encoding="utf-8"); h.write_text(host,encoding="utf-8")
        return subprocess.run([sys.executable,str(ROOT/"check_update_version_contract.py"),
                               "--updater",str(u),"--host",str(h)],capture_output=True,text=True)

class SourceWiringTest(unittest.TestCase):
    def test_different_format_and_storage_have_same_contract(self):
        self.assertEqual(run_check(UPDATER,HOST).returncode,0)

    def test_comments_and_strings_are_not_calls(self):
        old="""
        // fun recordInstalledVersion() fun versionSummary() versionInfo?.text=versionSummary()
        /* nested /* example */ versionInfo=TextView(activity) */
        val sample="""+'"""上次版本： 当前版本： observed_version previous_version"""'
        self.assertNotEqual(run_check(old,HOST).returncode,0)
        for fake in ('// updater.recordInstalledVersion()', '/* updater.recordInstalledVersion() */',
                     'val note = "updater.recordInstalledVersion()"'):
            with self.subTest(fake=fake):
                self.assertNotEqual(run_check(UPDATER, HOST.replace("updater.recordInstalledVersion ()",fake)).returncode,0)

    def test_call_in_unrelated_method_does_not_establish_startup(self):
        other=HOST.replace("updater.recordInstalledVersion ()","") + "fun unrelated(){updater.recordInstalledVersion()}"
        self.assertNotEqual(run_check(UPDATER,other).returncode,0)

    def test_summary_declaration_without_call_site_is_not_enough(self):
        self.assertNotEqual(run_check(UPDATER.replace("show(versionSummary ())",""),HOST).returncode,0)
        self.assertNotEqual(run_check(UPDATER,HOST.replace("updater.versionSummary ()",'""')).returncode,0)

if __name__=="__main__":
    unittest.main()
