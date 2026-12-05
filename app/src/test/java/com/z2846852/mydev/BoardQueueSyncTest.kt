package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test

class BoardQueueSyncTest {
    private val repo="z2846852/mydev"
    private val first=PendingReview(repo,BoardCard("FB-1","第一条","IDEA",""),queued=true)
    private val second=PendingReview(repo,BoardCard("FB-2","第二条","IDEA",""),queued=true)
    private val alreadyWaiting=PendingReview(repo,BoardCard("FB-3","旧验收","PENDING_ACCEPTANCE",""))
    private val saved=listOf(first,second,alreadyWaiting)

    @Test fun startingIdeasAlwaysUploadsOnlyTheExplicitBatch(){
        listOf(false,true).forEach{ auto ->
            val selected=PendingReview.automaticScope(listOf(first,second),saved,auto)
            assertEquals(listOf(first,second),PendingReview.scoped(saved,selected))
        }
        val dragged=PendingReview.automaticScope(listOf(first),saved,false)
        assertEquals(listOf(first),PendingReview.scoped(saved,dragged))
    }

    @Test fun normalEditsRespectTheSettingAndManualRetrySeesAllQueuedRows(){
        assertEquals(emptyList<PendingReview>(),PendingReview.scoped(saved,PendingReview.automaticScope(listOf(alreadyWaiting),saved,false)))
        assertEquals(saved,PendingReview.scoped(saved,PendingReview.automaticScope(listOf(alreadyWaiting),saved,true)))
        assertEquals(saved,PendingReview.scoped(saved,null))
    }
}
