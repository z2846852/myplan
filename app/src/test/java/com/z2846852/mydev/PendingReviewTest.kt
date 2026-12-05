package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class PendingReviewTest {
    @Test fun acceptsOnlyDeliveryRowsAndKeepsUnselectedRowsUntouched(){
        val id="FB-00000000-0000-0000-0000-000000000001"
        val other="FB-00000000-0000-0000-0000-000000000002"
        val raw="""{"schema_version":1,"items":[{"id":"$id","text":"热力图","status":"PENDING_ACCEPTANCE"},{"id":"$other","text":"备份目录","status":"NEEDS_DECISION","decision":"放哪里？"}]}"""
        val original=RequirementBoard.feedback(raw)
        assertEquals(listOf(id),original.filter(PendingReview::canAccept).map{it.id})
        val pending=PendingReview("z2846852/mysoul",original.first())
        assertEquals("PENDING_ACCEPTANCE",FeedbackInbox.rows(raw).first().getString("status"))
        assertEquals("ACCEPTED",pending.card().state)
        val uploaded=pending.apply(raw)
        assertEquals("ACCEPTED",FeedbackInbox.rows(uploaded).first().getString("status"))
        assertEquals("NEEDS_DECISION",FeedbackInbox.rows(uploaded).last().getString("status"))
        assertEquals(uploaded,pending.apply(uploaded))
    }
    @Test fun rejectionNeedsReasonAndReturnsToBacklogWithoutAcceptance(){
        val id="FB-00000000-0000-0000-0000-000000000001"
        val raw="""{"schema_version":1,"items":[{"id":"$id","text":"滑块","status":"PENDING_ACCEPTANCE"}]}"""
        val item=RequirementBoard.feedback(raw).single()
        val pending=PendingReview("z2846852/mysoul",item,"拖动时没有加载",rejected=true)
        assertTrue(pending.valid)
        assertTrue(PendingReview.parse(pending.json()).rejected)
        assertEquals(BoardLane.BACKLOG,pending.card().lane)
        val uploaded=pending.apply(raw)
        val row=FeedbackInbox.rows(uploaded).single()
        assertEquals("READY",row.getString("status"))
        assertEquals("拖动时没有加载",row.getString("acceptance_rejection"))
        assertEquals(uploaded,pending.apply(uploaded))
        assertTrue(runCatching{pending.copy(reply="").apply(raw)}.isFailure)
    }
    @Test fun decisionCanRetryAfterServerAcceptedReply(){
        val id="FB-00000000-0000-0000-0000-000000000001"
        val raw="""{"schema_version":1,"items":[{"id":"$id","text":"备份","status":"BLOCKED","decision":"目录？"}]}"""
        val entry=PendingReview("z2846852/mysoul",RequirementBoard.feedback(raw).single(),"用户自选")
        val once=entry.apply(raw)
        assertEquals("READY",entry.card().state)
        assertEquals(once,entry.apply(once))
        assertEquals("目录？",PendingReview.parse(entry.json()).item.decision)
    }
    @Test fun queueStagesLocallyAndRetryNeverRevertsClaimedTask(){
        val raw=FeedbackInbox.add(FeedbackInbox.empty,"未写草案",unassigned=true)
        val item=RequirementBoard.feedback(raw).single()
        val action=PendingReview("z2846852/mydev",item,queued=true)
        assertTrue(action.valid)
        assertEquals("IDEA",FeedbackInbox.rows(raw).single().getString("status"))
        assertEquals("READY",action.card().state)
        val restored=PendingReview.parse(action.json())
        assertTrue(restored.queued)
        assertTrue(restored.item.unassigned)
        val uploaded=restored.apply(raw)
        assertEquals("READY",FeedbackInbox.rows(uploaded).single().getString("status"))
        assertEquals(uploaded,restored.apply(uploaded))
        val claimed=FeedbackInbox.document(uploaded)
        claimed.getJSONArray("items").getJSONObject(0).put("status","IN_PROGRESS").put("claim",org.json.JSONObject().put("owner","other"))
        val claimedText=claimed.toString()
        assertEquals(claimedText,restored.apply(claimedText))
    }
    @Test fun queuedProposalSurvivesRestartAndConcurrentEditIsNotOverwritten(){
        val raw=FeedbackInbox.add(FeedbackInbox.empty,"点子")
        val id=FeedbackInbox.rows(raw).single().getString("id")
        val drafted=FeedbackInbox.reviseProposal(raw,id,"方案一")
        val action=PendingReview.parse(PendingReview("z2846852/mydev",RequirementBoard.feedback(drafted).single(),queued=true).json())
        assertEquals("方案一",action.item.proposal)
        assertTrue(runCatching{action.apply(FeedbackInbox.reviseProposal(drafted,id,"方案二"))}.isFailure)
        assertEquals("READY",FeedbackInbox.rows(action.apply(drafted)).single().getString("status"))
    }
}
