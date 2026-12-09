package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class BoardReviewKindTest {
    @Test fun splitIsExclusiveAndTerminalStatusIsNotInferredFromType(){
        val bug=BoardCard("FB-1","bug 招行不能新增工资","PENDING_ACCEPTANCE","")
        val issue=BoardCard("#2","不能保存","DONE","",kind=BoardReviewKind.fromLabels(setOf("type:bug")))
        val feature=BoardCard("FB-3","新增 Bug 看板","DONE","")
        val explicit=BoardCard("FB-4","bug 标签教程","PENDING_ACCEPTANCE","",kind="feature")
        val intervention=bug.copy(state="PENDING_INTERVENTION",decision="请确认")
        val cards=listOf(bug,issue,feature,explicit,intervention)
        assertEquals(listOf(bug,issue),cards.filter{BoardWorkflow.inReview(it,ReviewSlice.BUGS)})
        assertEquals(listOf(feature,explicit),cards.filter{BoardWorkflow.inReview(it,ReviewSlice.REQUIREMENTS)})
        assertEquals(listOf(intervention),cards.filter{BoardWorkflow.inReview(it,ReviewSlice.INTERVENTION)})
        assertEquals(cards,cards.filter{BoardWorkflow.inReview(it,ReviewSlice.ALL)})
    }
}
