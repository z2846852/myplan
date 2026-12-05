package com.z2846852.mydev

import org.junit.Assert.assertEquals
import org.junit.Test

class RequirementBoardTest {
    @Test fun deliveryAndAcceptanceAreDistinct() {
        assertEquals("待验收",BoardCard("x","x","DONE","").statusText)
        assertEquals(BoardLane.DECISION,BoardCard("x","x","DONE","").lane)
        assertEquals(BoardLane.DELIVERY,BoardCard("x","x","ACCEPTED","").lane)
        assertEquals("已验收",BoardCard("x","x","ACCEPTED","").statusText)
        assertEquals(BoardLane.ACTIVE,BoardCard("x","x","BLOCKED","").lane)
        assertEquals(BoardLane.ACTIVE,BoardCard("x","x","IN_PROGRESS","").lane)
    }
    @Test fun onlyExplicitInterventionIsShownInReview(){
        val id="FB-00000000-0000-0000-0000-000000000001"
        for(state in listOf("BLOCKED","NEEDS_DECISION","PENDING_APPROVAL","PENDING_INTERVENTION")){
            val noQuestion=BoardCard(id,"等待 CI",state,"")
            assertEquals(BoardLane.ACTIVE,noQuestion.lane)
            assertEquals(false,PendingReview.canAnswer(noQuestion))
            val question=BoardCard(id,"目录权限",state,"",decision="请授予目标目录权限")
            assertEquals(BoardLane.DECISION,question.lane)
            assertEquals("待介入",question.statusText)
            assertEquals(true,PendingReview.canAnswer(question))
        }
        assertEquals(BoardLane.ACTIVE,BoardCard(id,"CI失败","IN_PROGRESS","").lane)
        assertEquals("待验收",BoardCard(id,"CI通过","PENDING_ACCEPTANCE","").statusText)
    }
    @Test fun acceptanceOnlyChangesTheSelectedDeliveredFeedback(){
        val id="FB-00000000-0000-0000-0000-000000000001"
        val other="FB-00000000-0000-0000-0000-000000000002"
        val raw="""{"schema_version":1,"items":[{"id":"$id","text":"扫码","status":"DONE","extra":"keep"},{"id":"$other","text":"目录","status":"NEW"}]}"""
        val accepted=FeedbackInbox.rows(RequirementBoard.acceptFeedback(raw,id,"扫码"))
        assertEquals("ACCEPTED",accepted[0].getString("status"))
        assertEquals("keep",accepted[0].getString("extra"))
        assertEquals("NEW",accepted[1].getString("status"))
        assertEquals(true,runCatching{RequirementBoard.acceptFeedback(raw,other,"目录")}.isFailure)
        assertEquals(true,runCatching{RequirementBoard.acceptFeedback(raw,id,"旧描述")}.isFailure)
    }
    @Test fun historicalIssueCloseIsNotUserAcceptance() {
        fun ticket(reason:String)=QueueTicket(42,"配对","",emptySet(),"closed",reason)
        assertEquals("未标记状态",RequirementBoard.issue(ticket("completed")).statusText)
        assertEquals("已搁置",RequirementBoard.issue(ticket("not_planned")).statusText)
        assertEquals("未标记状态",RequirementBoard.issue(ticket("")).statusText)
    }
    @Test fun incomingFeedbackAppearsEvenWithoutExistingBoardCache(){
        val card=BoardCard("FB-test","日记 Git 戳","IDEA","")
        val created=mergeFeedbackSnapshot(null,listOf(card))
        assertEquals(listOf(card),created.cards)
        assertEquals(0L,created.checkedAt)
        val ar=BoardCard("AR-001","历史规则","UNKNOWN","")
        val merged=mergeFeedbackSnapshot(CachedBoard(listOf(ar),10L),listOf(card))
        assertEquals(listOf(card,ar),merged.cards)
        assertEquals(10L,merged.checkedAt)
    }
    @Test fun formalRequirementWithoutExplicitStateStaysUnmarked() {
        val row=EditableRequirement("AR-001","相册","扫码连接","连接成功","真机待验")
        val card=RequirementBoard.formal(row)
        assertEquals("未标记状态",card.statusText)
        assertEquals(null,card.lane)
        assertEquals(BoardLane.BACKLOG,BoardCard("x","x","NEW","").lane)
        assertEquals(null,BoardCard("x","x","PARKED","").lane)
    }
}
