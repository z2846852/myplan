package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class RequirementQueueTest {
    private fun ticket(n:Int,labels:Set<String> = setOf("soul:new"),state:String="open",reason:String="")=
        QueueTicket(n,"[NEW] test","",labels,state,reason)
    @Test fun statesAreIndependentOfCI(){
        assertEquals("待拆解",ticket(1).status)
        assertEquals("开发中",ticket(2,setOf("soul:in-progress")).status)
        assertEquals("待验收",ticket(3,setOf("soul:review")).status)
        assertEquals("已搁置",ticket(4,state="closed",reason="not_planned").status)
        assertEquals("已完成",ticket(5,state="closed",reason="completed").status)
        assertEquals("已关闭·原因未知",ticket(6,state="closed").status)
    }
    @Test fun parentAndTaskCountsStaySeparate(){
        val summary=QueueSummary.from(listOf(ticket(1),ticket(2,state="closed",reason="completed"),
            ticket(3,setOf("soul:task","soul:ready")),ticket(4,state="closed",reason="not_planned")))
        assertEquals(3,summary.requirements);assertEquals(1,summary.pending)
        assertEquals(1,summary.completed);assertEquals(1,summary.tasks);assertEquals(1,summary.pendingTasks)
    }
}
