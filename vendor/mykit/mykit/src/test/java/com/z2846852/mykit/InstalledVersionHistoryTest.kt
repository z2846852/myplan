package com.z2846852.mykit

import org.junit.Assert.*
import org.junit.Test

class InstalledVersionHistoryTest {
    @Test fun firstInstallDoesNotInventPreviousVersion(){
        val s=InstalledVersionHistory.observe("0.1.45",null,null)
        assertNull(s.previous)
        assertTrue(InstalledVersionHistory.summary(s.current,s.previous).contains("未知"))
    }
    @Test fun upgradeRecordsActualPreviousEvenWithSkippedReleases(){
        val s=InstalledVersionHistory.observe("0.1.48","0.1.45","0.1.40")
        assertEquals("0.1.45",s.previous)
        assertEquals(s,InstalledVersionHistory.observe("0.1.48",s.current,s.previous))
        assertTrue(InstalledVersionHistory.summary(s.current,s.previous).contains("上次版本：0.1.45"))
    }
    @Test fun missingObservedRetainsValidHistory(){
        assertEquals("4",InstalledVersionHistory.observe("5",null,"4").previous)
        assertNull(InstalledVersionHistory.observe("5","5","5").previous)
    }
    @Test fun failedOrCancelledInstallDoesNotAdvanceHistory(){
        val s=InstalledVersionHistory.observe("5","5","4")
        assertEquals("4",s.previous)
        assertEquals("5",s.current)
    }
}
