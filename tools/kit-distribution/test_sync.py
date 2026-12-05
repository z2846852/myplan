import unittest
from unittest.mock import patch
import sync
ITEM={"source":"mykit/src/main/snapshot.js","destination":"vendor/calendar.js","baseline":"a"*40}
POLICY={"myplan":{"catalog":"mydev","groups":{"calendar":{"legacyLock":None,"files":[{"source":ITEM["source"],"destination":ITEM["destination"]}]}}}}
def catalog(item=ITEM, manual=False):
    return {"schema":1,"source":sync.SOURCE,"hosts":{"mydev":{"branch":"main","groups":{"calendar":{"manual":manual,"files":[item]}}}}}
class SyncTests(unittest.TestCase):
    def test_alias_and_scope(self):
        self.assertEqual(set(sync.approved_specs(catalog(), POLICY)),{"myplan"})
        self.assertEqual(sync.approved_specs(catalog(manual=True), POLICY)["myplan"]["groups"],{})
        for bad in [dict(ITEM,source="signing/old.p12"),dict(ITEM,destination=".github/workflows/new.yml"),dict(ITEM,profile="secret")]:
            with self.assertRaises(ValueError):sync.approved_specs(catalog(bad), POLICY)
    def test_preview_conflict_and_non_force(self):
        target=sync.approved_specs(catalog(), POLICY)["myplan"]
        actual={ITEM["destination"]:{"sha":"a"*40,"mode":"100644"}}
        writes=[]
        def api(repo, path, method="GET", body=None):
            if method=="GET":return {"object":{"sha":"b"*40 if repo==sync.SOURCE else "host"}}
            writes.append((repo,path,method,body))
            return {"sha":"new"}
        with patch.object(sync,"api",side_effect=api),patch.object(sync,"tree",return_value=("tree",actual)),patch.object(sync,"file_json",return_value=None),patch.object(sync,"render",return_value=b"new"):
            self.assertEqual(sync.sync_host("myplan",target,"b"*40,False),{"calendar":"outdated"})
            self.assertFalse(writes)
            sync.sync_host("myplan",target,"b"*40,True)
            self.assertEqual(writes[-1],("z2846852/myplan","git/refs/heads/main","PATCH",{"sha":"new","force":False}))
            writes.clear()
            actual[ITEM["destination"]]["sha"]="local"
            with self.assertRaisesRegex(RuntimeError,"no writes"):sync.sync_host("myplan",target,"b"*40,True)
            self.assertFalse(writes)
    def test_separate_source_write_guard(self):
        with self.assertRaisesRegex(RuntimeError,"read only"):
            sync.api(sync.SOURCE,"git/trees","POST",{})
