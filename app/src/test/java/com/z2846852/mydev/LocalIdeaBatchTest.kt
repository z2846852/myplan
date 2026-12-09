package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test
class LocalIdeaBatchTest {
    private val repo="z2846852/myplan"
    @Test fun firstUploadIsReadyAndKeepsUnrelatedRemoteRows(){
        val capture=FeedbackInbox.add(FeedbackInbox.empty,"本地点子",unassigned=true)
        val card=RequirementBoard.feedback(capture).single()
        val remote=FeedbackInbox.add(FeedbackInbox.empty,"另一台新增")
        val staged=PendingReview(repo,card,queued=true,localCapture=capture)
        val roundtrip=PendingReview.parse(staged.json())
        val first=roundtrip.apply(remote)
        val rows=FeedbackInbox.rows(first)
        assertEquals(2,rows.size)
        assertEquals("READY",rows.single{it.getString("id")==card.id}.getString("status"))
        assertEquals("IDEA",rows.single{it.getString("text")=="另一台新增"}.getString("status"))
        assertEquals(first,roundtrip.apply(first))
    }
    @Test fun unapprovedDraftIsNotInAutomaticScope(){
        val capture=FeedbackInbox.add(FeedbackInbox.empty,"本地点子",unassigned=true)
        val one=PendingReview(repo,RequirementBoard.feedback(capture).single(),queued=true,localCapture=capture)
        val other=PendingReview(repo,BoardCard("FB-other","Other","PENDING_ACCEPTANCE",""))
        assertEquals(setOf(one.item.id),PendingReview.automaticScope(listOf(one),listOf(one,other),false))
    }
}
