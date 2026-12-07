package com.z2846852.mydev
import org.junit.Test
import org.junit.Assert.*
class KitCompareTest {
    @Test fun registeredOverlayStaysManualButUnregisteredChangesStillConflict(){
        assertEquals(KitState.MANUAL,KitCompare.state("overlay","upstream","upstream","overlay"))
        assertEquals(KitState.MANUAL,KitCompare.state("overlay","new-upstream","upstream","overlay"))
        assertEquals(KitState.CONFLICT,KitCompare.state("modified-overlay","upstream","upstream","overlay"))
        assertEquals(KitState.CONFLICT,KitCompare.state("overlay","upstream","upstream"))
        assertEquals(KitState.CONFLICT,KitCompare.state(null,"upstream","upstream",null))
        assertEquals(KitState.MANUAL,KitCompare.aggregate(listOf(KitState.MANUAL,KitState.OUTDATED)))
        assertEquals(KitState.CONFLICT,KitCompare.aggregate(listOf(KitState.MANUAL,KitState.CONFLICT)))
    }

    @Test fun progressUsesRegistryTotalsAndActualElapsedTime(){
        val row=KitInspectionProgress("mydev · 读取文件版本",3,8,listOf("a","b","c"),elapsedMs=2140)
        assertEquals("mydev · 读取文件版本 · 已处理 3/8，剩余 5 · 2秒",row.summary())
        assertEquals("读取组件登记清单 · 1秒",KitInspectionProgress("读取组件登记清单",elapsedMs=812).summary())
    }
    @Test fun comparesContentNotRepositoryHead(){
        assertEquals(KitState.CURRENT,KitCompare.state("a","a","b"))
        assertEquals(KitState.OUTDATED,KitCompare.state("a","b","a"))
        assertEquals(KitState.CONFLICT,KitCompare.state("x","b","a"))
        assertEquals(KitState.CONFLICT,KitCompare.state(null,"b","a"))
        assertEquals(KitState.UNKNOWN,KitCompare.aggregate(emptyList()))
        assertEquals(KitState.CONFLICT,KitCompare.aggregate(listOf(KitState.OUTDATED,KitState.CONFLICT)))
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391",KitCompare.blobSha(byteArrayOf()))
    }
}
