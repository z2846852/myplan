package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class KitWorkflowTest {
    @Test fun correlatesOnlyOneNewManualRun(){
        assertEquals(3L,KitWorkflow.uniqueNewRun(setOf(1L,2L),listOf(3L,2L,1L)))
        assertNull(KitWorkflow.uniqueNewRun(setOf(1L,2L),listOf(2L,1L)))
        assertNull(KitWorkflow.uniqueNewRun(setOf(1L,2L),listOf(4L,3L,2L,1L)))
    }
    @Test fun confirmsOnlyEligibleHostSourceWritesAndSeparateRelease(){
        assertTrue(KitWorkflow.confirmation.contains("自动同步且无冲突"))
        assertTrue(KitWorkflow.confirmation.contains("各仓库仍由自己的工作流构建和发布"))
        assertTrue(KitWorkflow.confirmation.contains("不受本机隐藏设置影响"))
    }
    @Test fun successDoesNotClaimAllHostsUpdated(){
        assertTrue(KitWorkflow.resultMessage("success").contains("冲突"))
        assertTrue(KitWorkflow.resultMessage("failure").contains("失败"))
        assertTrue(KitWorkflow.resultMessage("cancelled").contains("取消"))
    }
}
