package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class BoardReviewFixTest {
    private val id="FB-10000000-0000-4000-a000-000000000001"
    private fun inbox(status:String)="""{"schema_version":1,"items":[{"id":"$id","text":"原始反馈","status":"$status","disposition":"测试通过","refs":["证据"]}]}"""
    @Test fun reopenAndEditSameCardWithoutDroppingPriorEvidence(){
        val input=inbox("ACCEPTED")
        val card=RequirementBoard.feedback(input).single()
        val reopen=PendingReview("z2846852/mydev",card,"第一次复现",rejected=true)
        assertTrue(reopen.valid)
        assertEquals("READY",reopen.card().state)
        val opened=reopen.apply(input)
        assertEquals(opened,reopen.apply(opened))
        val ready=RequirementBoard.feedback(opened).single()
        val edit=PendingReview("z2846852/mydev",ready,"补充复现步骤",editBacklog=true)
        assertTrue(edit.valid)
        assertEquals(edit,PendingReview.parse(edit.json()))
        val edited=edit.apply(opened)
        assertEquals(edited,edit.apply(edited))
        val row=FeedbackInbox.rows(edited).single()
        assertEquals(id,row.getString("id"))
        assertEquals("原始反馈",row.getString("text"))
        assertEquals("READY",row.getString("status"))
        assertEquals("测试通过",row.getString("disposition"))
        assertEquals("证据",row.getJSONArray("refs").getString(0))
        assertEquals("第一次复现",row.getJSONArray("acceptance_rejections").getString(0))
        assertEquals("补充复现步骤",row.getString("follow_up"))
        assertThrows(IllegalArgumentException::class.java){edit.apply(inbox("IN_PROGRESS"))}
        assertThrows(IllegalArgumentException::class.java){edit.copy(reply="并发修改").apply(edited)}
    }
    @Test fun automaticUploadWaitsForTwoQuietMinutesAndCanBeCancelled(){
        val delay=ReviewUploadDelay()
        assertNull(delay.remaining(1))
        delay.changed(1_000)
        assertEquals(1L,delay.remaining(120_999))
        delay.changed(120_999)
        assertEquals(120_000L,delay.remaining(120_999))
        assertEquals(1L,delay.remaining(240_998))
        assertEquals(0L,delay.remaining(240_999))
        delay.cancel()
        assertNull(delay.remaining(250_000))
    }
}
