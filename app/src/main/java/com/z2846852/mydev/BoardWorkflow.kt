package com.z2846852.mydev

internal enum class ReviewSlice(val title:String){
    ALL("全部"), ACCEPTANCE("待验收"), REQUIREMENTS("需求"), BUGS("Bug"), INTERVENTION("待介入");
    companion object { val visible=listOf(ALL,REQUIREMENTS,BUGS,INTERVENTION) }
}

internal enum class BoardStep(val title:String,val hint:String) {
    IDEA("新点子","选中加入「未开始」，不会自动开工"),
    PLANNED_IDEA("已有草案","草案可编辑，确认后再加入队列"),
    QUEUED("可认领","等开发窗口认领；没有草案也可以开始"),
    CLAIMED("进行中","由已认领的开发窗口继续处理"),
    TO_CONTINUE("待继续处理","开发端继续处理，不需要你回复"),
    ACCEPTANCE("待验收","代码已交接，按说明确认或打回；测试状态单独查看"),
    INTERVENTION("待介入","需要你回答一个问题或完成指定操作"),
    ACCEPTED("已验收","已通过本人验收"),
    PARKED("已搁置","不计入当前待办"),
    UNKNOWN("未标记状态","缺少明确状态，不推断完成")
}

internal object BoardWorkflow {
    fun step(card:BoardCard):BoardStep=when(card.state){
        "IDEA"->if(card.proposal.isBlank())BoardStep.IDEA else BoardStep.PLANNED_IDEA
        "NEW","READY"->BoardStep.QUEUED
        "IN_PROGRESS"->if(card.claimOwner.isBlank())BoardStep.TO_CONTINUE else BoardStep.CLAIMED
        "PENDING_INTERVENTION","BLOCKED","NEEDS_DECISION","PENDING_APPROVAL"->
            if(card.needsIntervention)BoardStep.INTERVENTION else BoardStep.TO_CONTINUE
        "DONE","PENDING_ACCEPTANCE"->BoardStep.ACCEPTANCE
        "ACCEPTED"->BoardStep.ACCEPTED
        "PARKED"->BoardStep.PARKED
        else->BoardStep.UNKNOWN
    }
    fun inReview(card:BoardCard,slice:ReviewSlice)=when(slice){
        ReviewSlice.ALL->card.lane==BoardLane.DECISION
        ReviewSlice.ACCEPTANCE->step(card)==BoardStep.ACCEPTANCE
        ReviewSlice.REQUIREMENTS->step(card)==BoardStep.ACCEPTANCE&&!card.isBug
        ReviewSlice.BUGS->step(card)==BoardStep.ACCEPTANCE&&card.isBug
        ReviewSlice.INTERVENTION->step(card)==BoardStep.INTERVENTION
    }
    fun lane(card:BoardCard):BoardLane?=when(step(card)){
        BoardStep.IDEA,BoardStep.PLANNED_IDEA->BoardLane.IDEAS
        BoardStep.QUEUED->BoardLane.BACKLOG
        BoardStep.CLAIMED,BoardStep.TO_CONTINUE->BoardLane.ACTIVE
        BoardStep.ACCEPTANCE,BoardStep.INTERVENTION->BoardLane.DECISION
        BoardStep.ACCEPTED->BoardLane.DELIVERY
        else->null
    }
    val explanation="点子 → 未开始 → 进行中 → 待审核。\n\n未开始：已入队，等开发窗口认领；不会自动开工。\n待验收：代码合入后交接，CI 和出包另看，不代表已经验收。\n待介入：需要你补充信息、做决定或操作。回复后回到未开始。\n验收通过 → 已完成；打回 → 未开始。待上传是同步状态，不是工作状态。"
}

internal data class HistoryEvidence(val id:String,val type:String,val title:String,val date:String,val badge:String,val url:String) {
    companion object {
        fun issue(repo:String,number:Int,title:String,date:String,state:String,reason:String)=
            HistoryEvidence("$repo#"+number,"Issue",title,date,
                when{
                    state!="closed"->"未关闭"
                    reason=="completed"->"GitHub 标为已完成"
                    reason=="not_planned"->"已关闭 · 不计划做"
                    else->"已关闭 · 原因未知"
                },"https://github.com/$repo/issues/$number")

        fun commit(repo:String,sha:String,title:String,date:String)=
            HistoryEvidence("$repo@"+sha,"Git",title,date,"提交证据 · 未推断验收","https://github.com/$repo/commit/$sha")
    }
}

internal object PlanBrowse {
    fun draftKey(account:String,repo:String?)="idea-draft-v1/"+account.lowercase(java.util.Locale.ROOT)+"/"+(repo?.lowercase(java.util.Locale.ROOT)?:"*")
    fun canRefresh(active:Long,started:Long,closed:Boolean)=!closed && active==started
    fun differentCommits(build:Run?,test:Run?)=build!=null&&test!=null&&build.sha.isNotBlank()&&test.sha.isNotBlank()&&build.sha!=test.sha
}
