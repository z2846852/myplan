package com.z2846852.mydev
import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
class CognitionRunSummaryTest{
    private fun sample()=JSONObject().put("schema_version",1).put("status","completed").put("run_id","r1").put("date","2026-12-04").put("questionnaire_version",1).put("answer_version",1).put("total",51).put("fact",27).put("inference",15).put("unknown",9).put("initial",51).put("changed",0).put("unchanged",0).put("proposal_count",2).put("coverage","有限")
    @Test fun valid(){val r=CognitionRunSummary.parse(sample().toString());assertEquals(51,r.total);assertTrue(r.display().contains("未知 9"))}
    @Test(expected=IllegalArgumentException::class) fun badCount(){CognitionRunSummary.parse(sample().put("unknown",0).toString())}
    @Test(expected=IllegalArgumentException::class) fun incomplete(){CognitionRunSummary.parse(sample().put("status","running").toString())}
}
