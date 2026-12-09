package com.z2846852.mydev

import org.json.JSONObject

internal data class PendingReview(val repo:String,val item:BoardCard,val reply:String?=null,val rejected:Boolean=false,val queued:Boolean=false,val editBacklog:Boolean=false,val localCapture:String?=null){
    val label:String get()=if(editBacklog)"补充说明" else if(queued)"点子 → 未开始" else if(rejected)"验收未通过，打回未开始" else if(reply==null)"验收通过" else "回复并退回未开始"
    val valid:Boolean get()=if(editBacklog)canEditBacklog(item)&&!reply.isNullOrBlank() else if(queued)item.id.startsWith("FB-")&&item.state in setOf("IDEA","NEW") else if(rejected)(canAccept(item)||canReopen(item))&&!reply.isNullOrBlank() else if(reply==null)canAccept(item) else canAnswer(item)
    fun apply(text:String):String {
        if(editBacklog)return FeedbackInbox.editFollowUp(text,item,requireNotNull(reply))
        if(queued){
            val row=FeedbackInbox.rows(text).firstOrNull{it.getString("id")==item.id}
            if(row==null){
                val captured=localCapture?:error("点子已不存在，请刷新")
                require(FeedbackInbox.rows(captured).single().getString("id")==item.id){"本机草稿编号不一致"}
                val inserted=FeedbackInbox.merge(FeedbackInbox.empty,captured,text)
                return FeedbackInbox.queue(inserted,listOf(item))
            }
            // Retry after a lost receipt must not roll back an already claimed/delivered task.
            if(row.getString("text")==item.title&&row.getString("status") in setOf("READY","IN_PROGRESS","PENDING_INTERVENTION","BLOCKED","NEEDS_DECISION","PENDING_APPROVAL","DONE","PENDING_ACCEPTANCE","ACCEPTED"))return text
            return FeedbackInbox.queue(text,listOf(item))
        }
        if(rejected)return FeedbackInbox.rejectAcceptance(text,item,requireNotNull(reply))
        if(reply==null)return RequirementBoard.acceptFeedback(text,item.id,item.title)
        val row=FeedbackInbox.rows(text).firstOrNull{it.getString("id")==item.id}
        if(row!=null&&row.getString("text")==item.title&&row.getString("status")=="READY"&&
            row.optString("decision")==item.decision&&row.optString("review_reply")==reply)return text
        return FeedbackInbox.respondToReview(text,item,reply)
    }
    fun card()=item.copy(state=if(queued||reply!=null)"READY" else "ACCEPTED",followUp=if(editBacklog)reply.orEmpty() else item.followUp,detail=item.detail+"\n\n"+label+"（本机待上传）"+(if(rejected||editBacklog)"\n"+reply else ""))
    fun json()=JSONObject().put("repo",repo).put("id",item.id).put("title",item.title)
        .put("state",item.state).put("detail",item.detail).put("decision",item.decision).put("rejected",rejected)
        .put("target_repo",item.targetRepo).put("unassigned",item.unassigned).put("queued",queued).put("proposal",item.proposal).put("follow_up",item.followUp).put("edit_backlog",editBacklog)
        .also{if(reply!=null)it.put("reply",reply);if(localCapture!=null)it.put("local_capture",localCapture)}
    companion object{
        /** Queue consent applies to those selected ideas only; it never flushes unsent reviews. */
        fun automaticScope(staged:List<PendingReview>, saved:List<PendingReview>, auto:Boolean):Set<String>{
            val justQueued=staged.filter{it.queued}.map{it.item.id}.toSet()
            return if(justQueued.isNotEmpty())justQueued else if(auto)saved.map{it.item.id}.toSet() else emptySet()
        }
        fun scoped(saved:List<PendingReview>, onlyIds:Set<String>?):List<PendingReview> =
            if(onlyIds==null)saved else saved.filter{it.item.id in onlyIds}
        fun parse(json:JSONObject)=PendingReview(json.getString("repo"),BoardCard(json.getString("id"),
            json.getString("title"),json.getString("state"),json.optString("detail"),proposal=json.optString("proposal"),decision=json.optString("decision"),targetRepo=json.optString("target_repo"),unassigned=json.optBoolean("unassigned"),followUp=json.optString("follow_up")),
            json.optString("reply").takeIf{it.isNotBlank()},json.optBoolean("rejected"),json.optBoolean("queued"),json.optBoolean("edit_backlog"),json.optString("local_capture").takeIf{it.isNotBlank()})
        fun canAccept(card:BoardCard)=card.id.startsWith("FB-")&&card.state in setOf("DONE","PENDING_ACCEPTANCE")
        fun canReopen(card:BoardCard)=card.id.startsWith("FB-")&&card.state=="ACCEPTED"
        fun canEditBacklog(card:BoardCard)=card.id.startsWith("FB-")&&card.state=="READY"
        fun canAnswer(card:BoardCard)=card.id.startsWith("FB-")&&card.needsIntervention
    }
}
