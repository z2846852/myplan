import base64, json, unittest
from unittest.mock import patch
from claim_feedback import DIARY_BASE, DIARY_PATH, URL, load_inbox, transition

def envelope(doc):
    return {"content":base64.b64encode(json.dumps(doc).encode()).decode(),"sha":"0"*40}

class StorageTest(unittest.TestCase):
    doc={"schema_version":1,"items":[]}
    meta={"full_name":"z2846852/mydiary","private":True,"visibility":"private","default_branch":"master"}

    def test_reads_private_inbox_directly_without_legacy_repository(self):
        with patch("claim_feedback.request",side_effect=[self.meta,envelope(self.doc)]) as call:
            self.assertEqual(load_inbox()[:2],(URL,"master"))
            self.assertEqual(call.call_count,2)
            self.assertEqual(call.call_args_list[0].kwargs["url"],DIARY_BASE)
            self.assertEqual(call.call_args_list[1].kwargs["url"],DIARY_BASE+"/contents/"+DIARY_PATH)

    def test_refuses_wrong_or_public_destination_before_reading_data(self):
        for meta in (dict(self.meta,private=False),dict(self.meta,visibility="public"),dict(self.meta,full_name="other/diary"),dict(self.meta,default_branch="")):
            with patch("claim_feedback.request",return_value=meta) as call:
                with self.assertRaises(ValueError): load_inbox()
                self.assertEqual(call.call_count,1)

    def test_rejects_migration_pointer_as_live_private_data(self):
        pointer={"schema_version":2,"storage":"private-mydiary","repo":"z2846852/mydiary","path":DIARY_PATH}
        with patch("claim_feedback.request",side_effect=[self.meta,envelope(pointer)]):
            with self.assertRaises(ValueError): load_inbox()

class ClaimTest(unittest.TestCase):
    def test_parallel_claims_and_release(self):
        d={"items":[{"id":"a","status":"READY","target_repo":"x/a"},{"id":"b","status":"READY","target_repo":"x/a"},{"id":"c","status":"READY","target_repo":"x/c"}]}
        self.assertEqual(transition(d,"claim","one")["id"],"a")
        with self.assertRaises(ValueError): transition(d,"claim","one")
        self.assertEqual(transition(d,"claim","two")["id"],"c")
        with self.assertRaises(ValueError): transition(d,"claim","three")
        with self.assertRaises(ValueError): transition(d,"finish","two","a","READY","wrong owner")
        transition(d,"heartbeat","one","a",note="working")
        self.assertEqual(d["items"][0]["progress"],"working")
        transition(d,"finish","one","a","PENDING_ACCEPTANCE","verified")
        self.assertEqual(transition(d,"claim","three")["id"],"b")
    def test_unassigned_conflict(self):
        d={"items":[{"id":"a","status":"READY","target_repo":"x/a"},{"id":"b","status":"READY","unassigned":True}]}
        transition(d,"claim","one")
        transition(d,"claim","two")
        with self.assertRaises(ValueError): transition(d,"heartbeat","two","b",project="x/a")
        transition(d,"heartbeat","two","b",project="x/b")
        self.assertEqual(d["items"][1]["target_repo"],"x/b")
    def test_intervention_requires_question_and_rejects_old_states(self):
        d={"items":[{"id":"a","status":"READY"}]}
        transition(d,"claim","one")
        for state in ("BLOCKED","NEEDS_DECISION","PENDING_APPROVAL","PENDING_INTERVENTION"):
            with self.assertRaises(ValueError): transition(d,"finish","one","a",state,"CI waiting")
        self.assertEqual(d["items"][0]["status"],"IN_PROGRESS")
        transition(d,"finish","one","a","PENDING_INTERVENTION","permission missing",question="Please grant access to the test folder")
        self.assertEqual(d["items"][0]["decision"],"Please grant access to the test folder")
        self.assertEqual(d["items"][0]["status"],"PENDING_INTERVENTION")
    def test_claim_ready_then_synced_ideas_without_proposals(self):
        d={"items":[{"id":"a","status":"IDEA","target_repo":"x/a"},{"id":"b","status":"READY","target_repo":"x/b"},{"id":"c","status":"NEW","target_repo":"x/c"}]}
        self.assertEqual(transition(d,"claim","one")["id"],"b")
        with self.assertRaises(ValueError): transition(d,"claim","one","a")
        transition(d,"finish","one","b","PENDING_ACCEPTANCE","测试点：提交已核对；真机未跑")
        self.assertEqual(d["items"][1]["disposition"],"测试点：提交已核对；真机未跑")
        self.assertEqual(transition(d,"claim","one")["id"],"a")
        self.assertEqual(transition(d,"claim","two","c")["status"],"IN_PROGRESS")
    def test_idea_cannot_bypass_repo_claim_or_review(self):
        d={"items":[{"id":"a","status":"READY","target_repo":"x/a"},{"id":"b","status":"IDEA","target_repo":"x/a"},{"id":"c","status":"PENDING_ACCEPTANCE","target_repo":"x/c"}]}
        transition(d,"claim","one")
        for id in (None,"b","c"):
            with self.assertRaises(ValueError): transition(d,"claim","two",id)
if __name__=="__main__": unittest.main()
