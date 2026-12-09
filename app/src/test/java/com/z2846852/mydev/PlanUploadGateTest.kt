package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class PlanUploadGateTest {
    @Test fun rejectsConcurrentWriterAndCanRetryAfterRelease(){
        val gate=PlanUploadGate()
        assertFalse(gate.get())
        assertTrue(gate.acquire())
        assertTrue(gate.get())
        assertFalse(gate.acquire())
        gate.finish()
        assertFalse(gate.get())
        assertTrue(gate.acquire())
    }

    @Test fun explainsEveryUserVisibleStage(){
        assertEquals(listOf("1/4 读取远端","2/4 校对本地变更","3/4 提交 GitHub","4/4 核对回执"),
            (1..4).map(PlanUploadStage::message))
    }
}
