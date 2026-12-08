package com.z2846852.mydev

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KitWorkflowTest {
    private val source="mykit/src/main/java/component.kt"
    private val destination="vendor/mykit/component.kt"
    private val baseline="a".repeat(40)
    private fun spec()=JSONObject("""{"legacyLock":"mykit-update.lock.json","files":[{"source":"$source","destination":"$destination","baseline":"$baseline"}]}""")
    private fun allowed()=JSONObject("""{"legacyLock":"mykit-update.lock.json","files":[{"source":"$source","destination":"$destination"}]}""")
    @Test fun permitsExactReviewedMapping(){
        KitDistributionPolicy.approveGroup(spec(),allowed())
        assertTrue(KitDistributionPolicy.eligible("mythink"))
        assertTrue(KitDistributionPolicy.eligible("myplan"))
        assertTrue(KitDistributionPolicy.eligible("bettergame"))
        assertTrue(KitDistributionPolicy.eligible("aw-android"))
        assertEquals("master",KitDistributionPolicy.branch("aw-android"))
        assertEquals("main",KitDistributionPolicy.branch("bettergame"))
        assertFalse(KitDistributionPolicy.eligible("mydev"))
        assertFalse(KitDistributionPolicy.eligible("mysoul"))
        assertFalse(KitDistributionPolicy.eligible("mydiary"))
    }
    @Test fun absentAndNullLegacyLockAreEquivalent(){
        val actual=spec();actual.remove("legacyLock")
        KitDistributionPolicy.approveGroup(actual,allowed().put("legacyLock",JSONObject.NULL))
    }
    @Test fun refusesChangedDestinationAndManualGroup(){
        val changed=spec()
        changed.getJSONArray("files").getJSONObject(0).put("destination","README.md")
        assertTrue(runCatching{KitDistributionPolicy.approveGroup(changed,allowed())}.isFailure)
        assertTrue(runCatching{KitDistributionPolicy.approveGroup(spec().put("manual",true),allowed())}.isFailure)
    }
    @Test fun refusesChangedLockProfileOrInvalidBaseline(){
        assertTrue(runCatching{KitDistributionPolicy.approveGroup(spec().put("legacyLock","other.json"),allowed())}.isFailure)
        for(pair in listOf("profile" to "game","baseline" to "invalid")){
            val changed=spec()
            changed.getJSONArray("files").getJSONObject(0).put(pair.first,pair.second)
            assertTrue(runCatching{KitDistributionPolicy.approveGroup(changed,allowed())}.isFailure)
        }
    }
    @Test fun usageReviewPinsAllBytesAndRejectsUnreviewedPaths(){
        val rule=allowed()
        rule.getJSONArray("files").getJSONObject(0).put("reviewedBlob",baseline)
        assertTrue(KitDistributionPolicy.reviewedUsage(rule,mapOf(destination to baseline)))
        assertFalse(KitDistributionPolicy.reviewedUsage(rule,mapOf(destination to "b".repeat(40))))
        assertFalse(KitDistributionPolicy.reviewedUsage(rule,mapOf(destination to baseline,"other" to baseline)))
        assertFalse(KitDistributionPolicy.reviewedUsage(rule,emptyMap()))
    }

    @Test fun confirmationDescribesExplicitScopeAndIndependentRelease(){
        assertTrue(KitWorkflow.confirmation.contains("只分发你选择的仓库"))
        assertTrue(KitWorkflow.confirmation.contains("本机 PAT"))
        assertTrue(KitWorkflow.confirmation.contains("源码同步不代表测试通过"))
        assertFalse(KitWorkflow.confirmation.contains("已通过 My Kit 测试"))
        assertTrue(KitWorkflow.confirmation.contains("各仓库仍由自己的工作流构建和发布"))
    }
}
