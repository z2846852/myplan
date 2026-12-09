package com.z2846852.mydev

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal enum class BoardLane(val title:String){
    IDEAS("点子"), BACKLOG("未开始"), ACTIVE("进行中"), DECISION("待审核"), DELIVERY("已完成")
}
internal data class BoardCard(val id:String,val title:String,val state:String,val detail:String,val proposal:String="",val decision:String="",val unassigned:Boolean=false,val targetRepo:String="",val claimOwner:String="",val claimedAt:String="",val followUp:String="",val kind:String=""){
    val isBug get()=BoardReviewKind.isBug(kind,title)
    val needsIntervention get()=state in setOf("PENDING_INTERVENTION","BLOCKED","NEEDS_DECISION","PENDING_APPROVAL")&&decision.isNotBlank()
    val lane get()=BoardWorkflow.lane(this)
    val statusColor get()=when(state){
        "IDEA","NEW","READY"->if(proposal.isBlank())"#9CCBFA" else "#A7DFC0"
        "IN_PROGRESS"->"#F6CB84"
        "PENDING_INTERVENTION","BLOCKED","NEEDS_DECISION","PENDING_APPROVAL"->if(needsIntervention)"#F3AAAA" else "#F6CB84"
        "DONE","PENDING_ACCEPTANCE"->"#D4C0F3"
        "ACCEPTED"->"#9AD9B3"
        else->"#B8BEC8"
    }
    val statusText get()=BoardWorkflow.step(this).title

}
internal object BoardReviewKind {
    private val bugLabels=setOf("bug","fix","defect","type:bug","soul:bug","故障","缺陷","错误")
    private val featureLabels=setOf("feature","enhancement","requirement","type:feature","需求","功能")
    private val prefix=Regex("""^(?:[\[【（(]\s*)?(?:bug(?=$|[\s:：\[【\]】)）\-]|[\u3400-\u9fff])|缺陷|故障|闪退|崩溃)""",RegexOption.IGNORE_CASE)
    fun isBug(kind:String,title:String):Boolean=when(kind.trim().lowercase(java.util.Locale.ROOT)){
        in bugLabels->true
        in featureLabels->false
        else->prefix.containsMatchIn(title.trim())
    }
    fun fromLabels(labels:Set<String>)=if(labels.any{it.trim().lowercase(java.util.Locale.ROOT) in bugLabels})"bug"
        else if(labels.any{it.trim().lowercase(java.util.Locale.ROOT) in featureLabels})"feature" else ""
}
internal object RequirementBoard{
    fun acceptFeedback(text:String,id:String,expectedTitle:String):String{
        val root=FeedbackInbox.document(text)
        val rows=root.getJSONArray("items")
        val row=(0 until rows.length()).map{rows.getJSONObject(it)}.firstOrNull{it.getString("id")==id}
            ?:error("反馈已不存在，请刷新")
        require(row.getString("text")==expectedTitle){"反馈已修改，请刷新后重新验收"}
        when(row.getString("status")){
            "ACCEPTED"->return text
            "DONE","PENDING_ACCEPTANCE"->row.put("status","ACCEPTED")
            else->error("反馈不在待验收状态，请刷新")
        }
        return root.toString(2)+"\n"
    }

    fun feedback(text:String)=FeedbackInbox.rows(text).map{
        val raw=it.getString("text")
        val proposal=it.optString("proposal")
        val detail=listOf(raw,proposal.takeIf{p->p.isNotBlank()}?.let{p->"可编辑草案：\n"+p}.orEmpty(),
            it.optString("decision").takeIf{p->p.isNotBlank()}?.let{p->"需要你介入：\n"+p}.orEmpty(),it.optString("progress"),it.optString("review_reply").takeIf{p->p.isNotBlank()}?.let{p->"你的回复：\n"+p}.orEmpty(),it.optString("acceptance_rejection").takeIf{p->p.isNotBlank()}?.let{p->"上次打回原因：\n"+p}.orEmpty(),it.optString("follow_up").takeIf{p->p.isNotBlank()}?.let{p->"补充说明：\n"+p}.orEmpty(),it.optString("disposition"),
            it.optJSONArray("refs")?.let{a->(0 until a.length()).joinToString("\n"){i->a.optString(i)}}.orEmpty())
            .filter{part->part.isNotBlank()}.joinToString("\n\n")
        val status=it.getString("status").trim().uppercase(java.util.Locale.ROOT)
        BoardCard(it.getString("id"),raw,if(status=="NEW")"IDEA" else status,detail,proposal,it.optString("decision"),it.optBoolean("unassigned"),it.optString("target_repo"),it.optJSONObject("claim")?.optString("owner").orEmpty(),it.optJSONObject("claim")?.optString("claimed_at").orEmpty(),it.optString("follow_up"),listOf("kind","type","category").map{key->it.optString(key)}.firstOrNull{it.isNotBlank()}.orEmpty())
    }
    fun formal(r:EditableRequirement)=BoardCard(r.id,r.requirement,"UNKNOWN","验收："+r.acceptance+"\n\n测试覆盖："+r.coverage)
    fun issue(r:QueueTicket):BoardCard{
        val state=when{
            r.state=="closed"->when(r.reason){
                "not_planned"->"PARKED"
                "completed"->when{ "soul:accepted" in r.labels->"ACCEPTED"; "soul:review" in r.labels->"PENDING_ACCEPTANCE"; else->"UNKNOWN" }
                else->"UNKNOWN"
            }
            "soul:blocked" in r.labels || "soul:needs-decision" in r.labels->"NEEDS_DECISION"
            "soul:accepted" in r.labels->"ACCEPTED"
            "soul:review" in r.labels->"PENDING_ACCEPTANCE"
            "soul:in-progress" in r.labels->"IN_PROGRESS"
            "soul:ready" in r.labels->"READY"
            else->"UNKNOWN"
        }
        return BoardCard("#"+r.number,r.displayTitle,state,r.url,kind=BoardReviewKind.fromLabels(r.labels))
    }
}
internal data class CachedBoard(val cards:List<BoardCard>,val checkedAt:Long)
internal fun mergeFeedbackSnapshot(old:CachedBoard?,feedback:List<BoardCard>)=
    CachedBoard(feedback+old?.cards.orEmpty().filterNot{it.id.startsWith("FB-")},old?.checkedAt?:0L)
internal class BoardCache(context:Context){
    private val prefs=context.getSharedPreferences("requirement_board_v1",Context.MODE_PRIVATE)
    fun clear(){prefs.edit().clear().apply()}
    fun get(repo:String):CachedBoard?{
        val text=prefs.getString(repo,null)?:return null
        return runCatching{
            val obj=JSONObject(text)
            val a=obj.getJSONArray("cards")
            CachedBoard((0 until a.length()).map{
                val r=a.getJSONObject(it)
                val id=r.getString("id")
                val status=r.getString("state")
                BoardCard(id,r.getString("title"),if(id.startsWith("FB-")&&status=="NEW")"IDEA" else status,r.getString("detail"),r.optString("proposal"),r.optString("decision"),r.optBoolean("unassigned"),r.optString("target_repo"),r.optString("claim_owner"),r.optString("claimed_at"),r.optString("follow_up"),r.optString("kind"))
            },obj.getLong("checkedAt"))
        }.getOrNull()
    }
    private fun refreshKey(repo:String)="last-successful-read/"+repo.lowercase(java.util.Locale.ROOT)
    fun lastRefresh(repo:String)=prefs.getLong(refreshKey(repo),0L)
    fun saveRefresh(repo:String,cards:List<BoardCard>,checkedAt:Long){
        put(repo,CachedBoard(cards,checkedAt))
        prefs.edit().putLong(refreshKey(repo),checkedAt).apply()
    }
    fun mergeFeedback(repo:String,feedback:List<BoardCard>){
        val old=get(repo)
        put(repo,mergeFeedbackSnapshot(old,feedback))
    }
    fun put(repo:String,board:CachedBoard){
        val a=JSONArray()
        board.cards.forEach{a.put(JSONObject().put("id",it.id).put("title",it.title).put("state",it.state).put("detail",it.detail).put("proposal",it.proposal).put("decision",it.decision).put("unassigned",it.unassigned).put("target_repo",it.targetRepo).put("claim_owner",it.claimOwner).put("claimed_at",it.claimedAt).put("follow_up",it.followUp).put("kind",it.kind))}
        prefs.edit().putString(repo,JSONObject().put("cards",a).put("checkedAt",board.checkedAt).toString()).apply()
    }
}
