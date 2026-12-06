package com.z2846852.mydev

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Raw feedback, not automatically a DR or AR. Preserve unknown fields. */
internal object FeedbackInbox {
    const val PATH="data/requirements/inbox.json"
    const val LEGACY_REPO="z2846852/mydev"
    const val ACTIVE_REPO="z2846852/myplan"
    const val DIARY_REPO="z2846852/mydiary"
    const val DIARY_PATH="data/mydev/requirements/inbox.json"

    // Only this exact, known cutover marker can redirect the central inbox.
    // It has no items and an unsupported version so released clients cannot write through it.
    fun hasDiaryPointer(text:String):Boolean{
        val root=JSONObject(text)
        if(root.optInt("schema_version")==1)return false
        require(root.optInt("schema_version")==2&&root.optString("storage")=="private-mydiary"&&
            root.optString("repo")==DIARY_REPO&&root.optString("path")==DIARY_PATH&&root.length()==4){
            "反馈文件版本或迁移目标不支持"
        }
        return true
    }

    fun privateDiaryBranch(info:JSONObject):String{
        require(info.optString("full_name").equals(DIARY_REPO,true)&&info.optBoolean("private")&&
            info.optString("visibility","private")=="private"){"myplan 数据只允许存入指定私有 mydiary"}
        return info.optString("default_branch").also{require(it.isNotBlank()){"mydiary 没有默认分支"}}
    }
    // The active public source repo never stores the private queue.
    fun activeDocument(repo:String,authenticated:Boolean,readInfo:(String)->JSONObject,
        readFile:(String,String,String)->RequirementDocument):RequirementDocument?{
        if(!repo.equals(ACTIVE_REPO,true))return null
        require(authenticated){"请配置可读取私有 mydiary 的 PAT"}
        val branch=privateDiaryBranch(readInfo(DIARY_REPO))
        val moved=readFile(DIARY_REPO,DIARY_PATH,branch)
        require(moved.sha.isNotBlank()){"中央反馈文件缺少版本"}
        document(moved.text)
        return moved.copy(branch="main",diaryBranch=branch)
    }
    val empty get()=JSONObject().put("schema_version",1).put("items",JSONArray()).toString(2)+"\n"
    fun document(text:String):JSONObject=JSONObject(text).also{root->
        require(root.getInt("schema_version")==1){"反馈文件版本不支持"}
        val seen=hashSetOf<String>()
        val a=root.getJSONArray("items")
        for(i in 0 until a.length()){
            val row=a.getJSONObject(i)
            val id=row.getString("id")
            require(id.matches(Regex("FB-[0-9a-fA-F-]{36}"))&&seen.add(id)){"反馈 ID 无效或重复"}
            require(row.getString("text").isNotBlank()&&row.getString("status").isNotBlank()){"反馈内容或状态无效"}
        }
    }
    fun rows(text:String):List<JSONObject>{
        val a=document(text).getJSONArray("items")
        return (0 until a.length()).map{a.getJSONObject(it)}
    }
    private fun serialize(root:JSONObject,rows:List<JSONObject>):String{
        val a=JSONArray();rows.forEach{a.put(it)}
        return root.put("items",a).toString(2)+"\n"
    }
    fun add(text:String,raw:String,unassigned:Boolean=false):String{
        val value=raw.trim();require(value.isNotEmpty()&&value.length<=60000){"反馈不能为空或超过 60000 字符"}
        val row=JSONObject().put("id","FB-"+UUID.randomUUID()).put("text",value).put("status","IDEA")
        if(unassigned)row.put("unassigned",true)
        return serialize(document(text),rows(text)+row)
    }
    /** Legacy local drafts retain their stable IDs; remote migration preserves the same project. */
    fun withProject(text:String,repo:String,central:String):String{
        val root=document(text)
        val a=root.getJSONArray("items")
        if(!repo.equals(central,true))for(i in 0 until a.length()){
            val row=a.getJSONObject(i)
            if(row.optString("target_repo").isBlank()&&!row.optBoolean("unassigned"))row.put("target_repo",repo)
        }
        return root.toString(2)+"\n"
    }
    fun belongsTo(row:JSONObject,repo:String,central:String):Boolean =
        if(row.optBoolean("unassigned"))repo.equals(central,true)
        else row.optString("target_repo").ifBlank{central}.equals(repo,true)
    fun addForProject(text:String,raw:String,repo:String,central:String):String{
        val next=add(text,raw)
        val root=document(next)
        val a=root.getJSONArray("items")
        if(!repo.equals(central,true))a.getJSONObject(a.length()-1).put("target_repo",repo)
        return root.toString(2)+"\n"
    }
    fun edit(text:String,id:String,raw:String):String{
        val value=raw.trim();require(value.isNotEmpty()&&value.length<=60000)
        val rows=rows(text);require(rows.any{it.getString("id")==id})
        return serialize(document(text),rows.map{if(it.getString("id")==id)it.put("text",value) else it})
    }
    fun reviseProposal(text:String,id:String,value:String):String{
        val draft=value.trim()
        require(draft.length<=60000){"草案不能超过 60000 字符"}
        val root=document(text)
        val a=root.getJSONArray("items")
        val row=(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("id")==id}
            ?:error("点子已不存在")
        row.put("proposal",draft)
        return root.toString(2)+"\n"
    }
    fun assignProject(text:String,item:BoardCard,repo:String):String{
        require(ArchivePath.validRepo(repo))
        val root=document(text)
        val a=root.getJSONArray("items")
        val row=(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("id")==item.id}
            ?:error("点子已不存在，请刷新")
        require(row.getString("text")==item.title&&row.getString("status") in setOf("IDEA","NEW","READY")&&
            row.optBoolean("unassigned")&&row.optString("target_repo").isBlank()){"点子已变化，请刷新"}
        row.put("target_repo",repo).put("unassigned",false)
        return root.toString(2)+"\n"
    }
    fun queue(text:String,selected:List<BoardCard>):String{
        require(selected.isNotEmpty())
        val root=document(text)
        val a=root.getJSONArray("items")
        val rows=(0 until a.length()).map{a.getJSONObject(it)}.associateBy{it.getString("id")}
        selected.forEach{item->
            val row=rows[item.id]?:error("有点子已不存在，请刷新")
            val proposal=row.optString("proposal")
            require(row.getString("text")==item.title&&proposal==item.proposal){"点子或草案已改动，请刷新后重新确认"}
            require(row.optBoolean("unassigned")==item.unassigned&&row.optString("target_repo")==item.targetRepo){"项目归属已变化，请刷新"}
            when(row.getString("status")){
                "IDEA","NEW"->row.put("status","READY")
                "READY"->Unit
                else->error("有点子的状态已改动，请刷新")
            }
        }
        return root.toString(2)+"\n"
    }
    fun rejectAcceptance(text:String,item:BoardCard,reason:String):String{
        val why=reason.trim()
        require(why.isNotBlank()&&why.length<=60000){"请填写打回原因"}
        require(PendingReview.canAccept(item)||PendingReview.canReopen(item)){"只有待验收或已完成条目可以打回"}
        val root=document(text)
        val a=root.getJSONArray("items")
        val row=(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("id")==item.id}
            ?:error("条目已不存在，请刷新")
        require(row.getString("text")==item.title){"需求有变更，请刷新后重新验收"}
        val status=row.getString("status")
        if(status=="READY"&&row.optString("acceptance_rejection")==why)return text
        require(status==item.state&&status in setOf("DONE","PENDING_ACCEPTANCE","ACCEPTED")){"验收状态已变化，请刷新"}
        val history=row.optJSONArray("acceptance_rejections")?:JSONArray()
        history.put(why)
        row.put("acceptance_rejections",history).put("acceptance_rejection",why).put("status","READY")
        return root.toString(2)+"\n"
    }
    fun editFollowUp(text:String,item:BoardCard,note:String):String {
        val value=note.trim()
        require(value.isNotEmpty()&&value.length<=60000){"请填写补充说明"}
        val root=document(text)
        val rows=root.getJSONArray("items")
        val row=(0 until rows.length()).map{rows.getJSONObject(it)}.firstOrNull{it.getString("id")==item.id}
            ?:error("条目已不存在，请刷新")
        require(row.getString("text")==item.title&&row.getString("status")=="READY"){"条目已改动或已被认领，请刷新"}
        val prior=row.optString("follow_up")
        if(prior==value)return text
        require(prior==item.followUp){"补充说明已被修改，请刷新"}
        row.put("follow_up",value)
        return root.toString(2)+"\n"
    }
    fun respondToReview(text:String,item:BoardCard,reply:String):String{
        val value=reply.trim()
        require(value.isNotEmpty()&&value.length<=60000){"请写下回复"}
        val root=document(text)
        val a=root.getJSONArray("items")
        val row=(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("id")==item.id}
            ?:error("条目已不存在，请刷新")
        require(row.getString("text")==item.title&&row.optString("decision")==item.decision&&
            row.getString("status")==item.state&&PendingReview.canAnswer(item)){"问题或状态已变更，请刷新"}
        val replies=row.optJSONArray("review_replies")?:JSONArray()
        replies.put(JSONObject().put("decision",item.decision).put("reply",value))
        row.put("review_replies",replies).put("review_reply",value).put("status","READY")
        return root.toString(2)+"\n"
    }
    fun delete(text:String,id:String):String{
        val rows=rows(text);require(rows.any{it.getString("id")==id})
        return serialize(document(text),rows.filterNot{it.getString("id")==id})
    }
    fun diff(before:String,after:String):List<String>{
        val a=rows(before).associateBy{it.getString("id")};val b=rows(after).associateBy{it.getString("id")}
        return (a.keys+b.keys).mapNotNull{id->
            val old=a[id];val next=b[id]
            when{
                old==null->next!!.let{"+ "+it.getString("text")+it.optString("proposal").takeIf{p->p.isNotBlank()}.orEmpty().let{p->if(p.isBlank())"" else "\n草案："+p}}
                next==null->"- "+old.getString("text")
                old.toString()==next.toString()->null
                else->"~ "+old.getString("text")+"\n→ "+next.getString("text")+
                    (if(old.getString("status")!=next.getString("status"))"\n状态："+old.getString("status")+" → "+next.getString("status") else "")+
                    (if(old.optString("proposal")!=next.optString("proposal"))"\n旧草案："+old.optString("proposal")+"\n新草案："+next.optString("proposal") else "")
            }
        }
    }
    /** Three-way merge by stable ID; concurrent edits to the same entry are explicit conflicts. */
    fun merge(base:String,local:String,remote:String):String{
        val a=rows(base).associateBy{it.getString("id")};val b=rows(local).associateBy{it.getString("id")};val c=rows(remote).associateBy{it.getString("id")}
        val result=(c.keys+b.keys+a.keys).mapNotNull{id->
            val old=a[id];val l=b[id];val r=c[id]
            when{
                l?.toString()==old?.toString()->r
                r?.toString()==old?.toString()||l?.toString()==r?.toString()->l
                else->error("反馈冲突："+id+"；本地草稿保留")
            }
        }
        return serialize(document(remote),result)
    }
}
