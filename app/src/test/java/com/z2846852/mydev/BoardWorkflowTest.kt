package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class BoardWorkflowTest {
    @Test fun scopedDraftAndIndependentDashboardLifetime(){
        assertNotEquals(PlanBrowse.draftKey("a",null),PlanBrowse.draftKey("a","a/b"))
        assertNotEquals(PlanBrowse.draftKey("a",null),PlanBrowse.draftKey("b",null))
        assertTrue(PlanBrowse.canRefresh(3,3,false))
        assertFalse(PlanBrowse.canRefresh(4,3,false))
        assertFalse(PlanBrowse.canRefresh(3,3,true))
        val r=Run("A","completed","success","")
        assertTrue(PlanBrowse.differentCommits(r,r.copy(sha="B")))
        assertFalse(PlanBrowse.differentCommits(r,r))
        assertFalse(PlanBrowse.differentCommits(r,null))
    }
    private fun row(state:String,decision:String="",owner:String="")=
        BoardCard("FB-00000000-0000-0000-0000-000000000001","sample",state,"",decision=decision,claimOwner=owner)

    @Test fun queuedWithoutProposalIsClaimableAndNotInProgress(){
        assertEquals(BoardStep.QUEUED,BoardWorkflow.step(row("READY")))
        assertEquals(BoardLane.BACKLOG,row("READY").lane)
        assertEquals(BoardStep.CLAIMED,BoardWorkflow.step(row("IN_PROGRESS",owner="worker")))
        assertEquals(BoardStep.TO_CONTINUE,BoardWorkflow.step(row("IN_PROGRESS")))
    }

    @Test fun distinguishesPersonalReviewFromAnInterventionAndBatchScope(){
        val delivery=row("PENDING_ACCEPTANCE")
        val intervention=row("PENDING_INTERVENTION",decision="Choose folder")
        val legacy=row("BLOCKED")
        assertTrue(BoardWorkflow.inReview(delivery,ReviewSlice.ACCEPTANCE))
        assertFalse(BoardWorkflow.inReview(delivery,ReviewSlice.INTERVENTION))
        assertTrue(BoardWorkflow.inReview(intervention,ReviewSlice.INTERVENTION))
        assertFalse(BoardWorkflow.inReview(intervention,ReviewSlice.ACCEPTANCE))
        assertFalse(BoardWorkflow.inReview(legacy,ReviewSlice.ALL))
        assertEquals(BoardLane.ACTIVE,legacy.lane)
        assertTrue(PendingReview.canAccept(delivery))
        assertFalse(PendingReview.canAccept(intervention))
    }

    @Test fun immutableHistoryEvidenceDoesNotBecomeAccepted(){
        val done=HistoryEvidence.issue("owner/repo",42,"Old fix","2026-01-02","closed","completed")
        val parked=HistoryEvidence.issue("owner/repo",43,"Declined","2026-01-02","closed","not_planned")
        val commit=HistoryEvidence.commit("owner/repo","a".repeat(40),"Old source change","2026-01-02")
        assertEquals("owner/repo#42",done.id)
        assertEquals("https://github.com/owner/repo/issues/42",done.url)
        assertEquals("GitHub 标为已完成",done.badge)
        assertEquals("已关闭 · 不计划做",parked.badge)
        assertTrue(commit.badge.contains("未推断验收"))
        assertNotEquals(done.id,commit.id)
    }
}
