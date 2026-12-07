package com.z2846852.mydev

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KitAutoTest {
    @Test fun changedApprovedCoreOnlyAndNeverTouchConflicts(){
        val approvals=JSONObject("""{"myplan":{"groups":{"updater":{},"calendar":{},"storage":{}}},"mythink":{"groups":{"updater":{}}},"mywork":{"groups":{"calendar":{}}}}""")
        val snap=KitSnapshot("a".repeat(40),listOf(
            KitRepo("z2846852/myplan",listOf(KitGroup("updater",KitState.OUTDATED,""),KitGroup("storage",KitState.CURRENT,""),
                KitGroup("calendar",KitState.CONFLICT,""),KitGroup("feature-usage",KitState.OUTDATED,""))),
            KitRepo("z2846852/mythink",listOf(KitGroup("updater",KitState.OUTDATED,""),KitGroup("upload",KitState.OUTDATED,""))),
            KitRepo("z2846852/mywork",listOf(KitGroup("calendar",KitState.CURRENT,""),KitGroup("updater",KitState.MANUAL,""))),
            KitRepo("third-party/myplan",listOf(KitGroup("updater",KitState.OUTDATED,""))),
            KitRepo("z2846852/dual-sub-replay",listOf(KitGroup("updater",KitState.MANUAL,"")))
        ))
        val result=KitAutoPolicy.targets(snap,approvals)
        assertEquals(mapOf("z2846852/myplan" to setOf("updater"),"z2846852/mythink" to setOf("updater")),result.automatic)
        assertTrue(result.blocked.contains("myplan/calendar"))
        assertTrue(result.blocked.contains("mythink/upload"))
    }

    @Test fun onlyExactOrDescendantReleaseAndUnknownBuildIsNotPublished(){
        val paths=setOf("vendor/UpdateManager.kt","mykit-components.lock.json")
        assertTrue(KitAutoPolicy.compatibleDescendant(JSONObject("""{"status":"ahead","files":[{"filename":"README.md"}]}"""),paths))
        assertFalse(KitAutoPolicy.compatibleDescendant(JSONObject("""{"status":"ahead","files":[{"filename":"vendor/UpdateManager.kt"}]}"""),paths))
        assertFalse(KitAutoPolicy.compatibleDescendant(JSONObject("""{"status":"ahead","files":[{"filename":"new.kt","previous_filename":"vendor/UpdateManager.kt"}]}"""),paths))
        assertFalse(KitAutoPolicy.compatibleDescendant(JSONObject("""{"status":"ahead"}"""),paths))
        assertFalse(KitAutoPolicy.compatibleDescendant(JSONObject("""{"status":"behind","files":[]}"""),paths))
        assertEquals("未看到对应出包",KitAutoPolicy.stage(false,"",""))
        assertEquals("出包排队/进行中",KitAutoPolicy.stage(true,"in_progress",""))
        assertEquals("出包成功，待核验发布",KitAutoPolicy.stage(true,"completed","success"))
        assertEquals("出包失败",KitAutoPolicy.stage(true,"completed","failure"))
    }
}
