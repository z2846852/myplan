package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class FeedbackInboxTest {
    @Test fun activeBoardReadsOnlyPrivateDiaryAndKeepsLogicalBranch(){
        val info=org.json.JSONObject().put("full_name",FeedbackInbox.DIARY_REPO).put("private",true)
            .put("visibility","private").put("default_branch","master")
        val content=FeedbackInbox.add(FeedbackInbox.empty,"test fixture")
        val calls=mutableListOf<String>()
        val doc=FeedbackInbox.activeDocument(FeedbackInbox.ACTIVE_REPO,true,{repo->
            calls.add(repo);info
        },{repo,path,branch->
            calls.add("$repo/$path@$branch")
            RequirementDocument(branch,"a".repeat(40),content)
        })!!
        assertEquals(listOf(FeedbackInbox.DIARY_REPO,
            FeedbackInbox.DIARY_REPO+"/"+FeedbackInbox.DIARY_PATH+"@master"),calls)
        assertEquals("main",doc.branch)
        assertEquals("master",doc.diaryBranch)
        assertEquals(content,doc.text)
        assertEquals(1,FeedbackInbox.rows(doc.text).size)
    }
    @Test fun activeBoardDoesNotFallBackToPublicStorage(){
        val info=org.json.JSONObject().put("full_name",FeedbackInbox.DIARY_REPO).put("private",true)
            .put("visibility","private").put("default_branch","master")
        val readInfo:(String)->org.json.JSONObject={info}
        val neverRead:(String,String,String)->RequirementDocument={_,_,_->error("unexpected read")}
        assertNull(FeedbackInbox.activeDocument("other/repo",true,readInfo,neverRead))
        assertTrue(runCatching{FeedbackInbox.activeDocument(FeedbackInbox.ACTIVE_REPO,false,readInfo,neverRead)}
            .exceptionOrNull() is IllegalArgumentException)
        info.put("private",false)
        assertTrue(runCatching{FeedbackInbox.activeDocument(FeedbackInbox.ACTIVE_REPO,true,readInfo,neverRead)}
            .exceptionOrNull() is IllegalArgumentException)
        info.put("private",true)
        assertTrue(runCatching{FeedbackInbox.activeDocument(FeedbackInbox.ACTIVE_REPO,true,readInfo){_,_,_->
            throw java.io.IOException("unavailable")
        }}.exceptionOrNull() is java.io.IOException)
    }

    @Test fun recognizesOnlyFixedMigrationPointer(){
        val marker="""{"schema_version":2,"storage":"private-mydiary","repo":"z2846852/mydiary","path":"data/mydev/requirements/inbox.json"}"""
        assertFalse(FeedbackInbox.hasDiaryPointer(FeedbackInbox.empty))
        assertTrue(FeedbackInbox.hasDiaryPointer(marker))
        assertTrue(runCatching{FeedbackInbox.document(marker)}.isFailure)
        assertTrue(runCatching{FeedbackInbox.hasDiaryPointer(marker.replace("z2846852/mydiary","other/diary"))}.isFailure)
        assertTrue(runCatching{FeedbackInbox.hasDiaryPointer(marker.replace("data/mydev/requirements/inbox.json","journal.txt"))}.isFailure)
    }

    @Test fun refusesPublicAndWrongStorage(){
        val info=org.json.JSONObject().put("full_name","z2846852/mydiary").put("private",true)
            .put("visibility","private").put("default_branch","master")
        assertEquals("master",FeedbackInbox.privateDiaryBranch(info))
        assertTrue(runCatching{FeedbackInbox.privateDiaryBranch(info.put("visibility","public"))}.isFailure)
        assertTrue(runCatching{FeedbackInbox.privateDiaryBranch(info.put("visibility","private").put("full_name","other/diary"))}.isFailure)
    }
    @Test fun offlineAddEditDeleteAndDiff(){
        val base=FeedbackInbox.empty
        val added=FeedbackInbox.add(base,"设置左，更新右")
        val id=FeedbackInbox.rows(added).single().getString("id")
        assertEquals(1,FeedbackInbox.diff(base,added).size)
        val edited=FeedbackInbox.edit(added,id,"设置在左边")
        assertEquals(id,FeedbackInbox.rows(edited).single().getString("id"))
        assertTrue(FeedbackInbox.diff(added,edited).single().startsWith("~"))
        assertTrue(FeedbackInbox.rows(FeedbackInbox.delete(edited,id)).isEmpty())
    }
    @Test fun ideasQueueOnlyAfterExplicitSelectionWithCurrentProposal(){
        val raw=FeedbackInbox.add(FeedbackInbox.add(FeedbackInbox.empty,"扫码"),"相册")
        val item=RequirementBoard.feedback(raw).first()
        assertEquals(BoardLane.IDEAS,item.lane)
        assertEquals(BoardLane.BACKLOG,RequirementBoard.feedback(FeedbackInbox.queue(raw,listOf(item))).first().lane)
        val drafted=FeedbackInbox.reviseProposal(raw,item.id,"首次扫码，之后自动重连")
        val selected=RequirementBoard.feedback(drafted).first()
        assertTrue(FeedbackInbox.diff(raw,drafted).single().contains("自动重连"))
        assertTrue(runCatching{FeedbackInbox.queue(drafted,listOf(item))}.isFailure)
        val queued=RequirementBoard.feedback(FeedbackInbox.queue(drafted,listOf(selected)))
        assertEquals(BoardLane.BACKLOG,queued.first().lane)
        assertEquals(BoardLane.IDEAS,queued.last().lane)
        assertEquals("扫码",queued.first().title)
    }
    @Test fun decisionAnswerReturnsToBacklogAndKeepsOriginalQuestion(){
        val raw="""{"schema_version":1,"items":[{"id":"FB-00000000-0000-0000-0000-000000000001","text":"备份","status":"NEEDS_DECISION","decision":"路径？"}]}"""
        val original=RequirementBoard.feedback(raw).single()
        val update=FeedbackInbox.respondToReview(raw,original,"用户选根目录")
        val row=FeedbackInbox.rows(update).single()
        assertEquals("READY",row.getString("status"))
        assertEquals("路径？",row.getString("decision"))
        assertEquals("用户选根目录",row.getString("review_reply"))
    }
    @Test fun captureAndQueueDoNotRequireProject(){
        val raw=FeedbackInbox.add(FeedbackInbox.empty,"先记个点子",unassigned=true)
        val card=RequirementBoard.feedback(raw).single()
        assertTrue(card.unassigned)
        val drafted=FeedbackInbox.reviseProposal(raw,card.id,"先做最小验证")
        val edited=RequirementBoard.feedback(drafted).single()
        assertEquals(BoardLane.BACKLOG,RequirementBoard.feedback(FeedbackInbox.queue(drafted,listOf(edited))).single().lane)
        val assigned=FeedbackInbox.assignProject(drafted,edited,"z2846852/mysoul")
        val ready=RequirementBoard.feedback(assigned).single()
        assertFalse(ready.unassigned)
        assertEquals("z2846852/mysoul",ready.targetRepo)
        assertEquals(BoardLane.BACKLOG,RequirementBoard.feedback(FeedbackInbox.queue(assigned,listOf(ready))).single().lane)
    }
    @Test fun mergeIndependentFeedbackAndRejectSameIdConflict(){
        val base=FeedbackInbox.empty
        val local=FeedbackInbox.add(base,"本地")
        val remote=FeedbackInbox.add(base,"远端")
        assertEquals(2,FeedbackInbox.rows(FeedbackInbox.merge(base,local,remote)).size)
        val id=FeedbackInbox.rows(local).single().getString("id")
        assertTrue(runCatching{FeedbackInbox.merge(local,FeedbackInbox.edit(local,id,"A"),FeedbackInbox.edit(local,id,"B"))}.isFailure)
        assertEquals(1,FeedbackInbox.rows(FeedbackInbox.merge(base,local,local)).size)
    }
    @Test fun centralProjectsAreIndependentAndLegacyIdsSurvive(){
        val central="z2846852/mydev"
        val soul="z2846852/mysoul"
        val legacy=FeedbackInbox.add(FeedbackInbox.empty,"旧点子")
        val legacyId=FeedbackInbox.rows(legacy).single().getString("id")
        val migrated=FeedbackInbox.withProject(legacy,soul,central)
        val item=FeedbackInbox.rows(migrated).single()
        assertEquals(legacyId,item.getString("id"))
        assertTrue(FeedbackInbox.belongsTo(item,soul,central))
        assertFalse(FeedbackInbox.belongsTo(item,central,central))
        val local=FeedbackInbox.withProject(FeedbackInbox.edit(legacy,legacyId,"旧点子补充"),soul,central)
        val other=FeedbackInbox.addForProject(migrated,"刷新","z2846852/mydev",central)
        val merged=FeedbackInbox.rows(FeedbackInbox.merge(migrated,local,other))
        assertEquals(2,merged.size)
        assertEquals("旧点子补充",merged.first{it.getString("id")==legacyId}.getString("text"))
        assertEquals(1,merged.count{FeedbackInbox.belongsTo(it,central,central)})
        val unassigned=FeedbackInbox.rows(FeedbackInbox.add(FeedbackInbox.empty,"未归类",true)).single()
        assertFalse(FeedbackInbox.belongsTo(unassigned,soul,central))
    }
}
