package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class BoardSyncTimingTest {
    @Test fun refreshOnlyWhenCacheIsStaleAndPolicyEnabled(){
        val last=1_000L
        assertFalse(BoardSyncTiming.shouldAutoRefresh(last,last+599_999,10,null,1))
        assertTrue(BoardSyncTiming.shouldAutoRefresh(last,last+600_000,10,null,1))
        assertFalse(BoardSyncTiming.shouldAutoRefresh(last,last+600_000,0,null,1))
        assertTrue(BoardSyncTiming.shouldAutoRefresh(0,last,10,null,1))
        assertFalse(BoardSyncTiming.shouldAutoRefresh(0,last,10,1,60_000))
        assertTrue(BoardSyncTiming.shouldAutoRefresh(0,last,10,1,60_001))
        assertTrue(BoardSyncTiming.shouldAutoRefresh(last,last+300_000,5,null,1))
    }
    @Test fun changingUploadWaitUsesTimeSinceLastEdit(){
        val delay=ReviewUploadDelay()
        delay.changed(1_000)
        assertEquals(1L,delay.remaining(120_999)!!)
        assertEquals(0L,delay.remaining(120_999,60_000)!!)
        assertEquals(180_001L,delay.remaining(120_999,300_000)!!)
        delay.changed(120_999)
        assertEquals(300_000L,delay.remaining(120_999,300_000)!!)
        assertEquals(2,BoardSyncTiming.upload(-1))
        assertEquals(10,BoardSyncTiming.refresh(-1))
    }
}
