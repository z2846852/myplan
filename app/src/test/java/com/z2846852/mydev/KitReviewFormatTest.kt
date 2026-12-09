package com.z2846852.mydev
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class KitReviewFormatTest {
    private val idea=KitReviewFormat.Idea("a",2,"建议","摘要","用例","https://github.com/z2846852/myplan")
    private fun base()=JSONObject("""{"schema_version":1,"decisions":{"a@1":{"selected":true},"other@1":{"selected":false}}}""")
    @Test fun preserveOldRevisionsAndOnlyUpdateExplicitChoice(){
        val old=base()
        val result=KitReviewFormat.apply(old,listOf(idea),mapOf("a@2" to true),"now").getJSONObject("decisions")
        assertTrue(result.getJSONObject("a@2").getBoolean("selected"))
        assertTrue(result.getJSONObject("a@1").getBoolean("selected"))
        assertFalse(result.getJSONObject("other@1").getBoolean("selected"))
        assertFalse(old.getJSONObject("decisions").has("a@2"))
    }
    @Test fun rejectsOutdatedSuggestion(){
        try{KitReviewFormat.apply(base(),listOf(idea),mapOf("a@1" to true),"now");fail("accepted stale revision")}
        catch(_:IllegalArgumentException){}
    }
}