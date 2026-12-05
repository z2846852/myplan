package com.z2846852.mydev

import org.json.JSONObject

/** Metadata only: never reads or stores personal answers. */
internal data class CognitionRunSummary(val runId:String,val date:String,val q:Int,val a:Int,val total:Int,val fact:Int,val inference:Int,val unknown:Int,val initial:Int,val changed:Int,val unchanged:Int,val proposals:Int,val coverage:String){
    companion object{
        const val REPO="z2846852/mydiary"
        fun privateBranch(info:JSONObject):String{
            require(info.optString("full_name").equals(REPO,true)&&info.optBoolean("private")&&
                info.optString("visibility","private")=="private"){"仅允许读取指定私有 mydiary 统计"}
            return info.optString("default_branch").also{require(it.isNotBlank()){"统计仓无默认分支"}}
        }
        const val PATH="data/cognition/run-summary.json"
        fun parse(raw:String):CognitionRunSummary{
            require(raw.toByteArray(Charsets.UTF_8).size<=64000)
            val j=JSONObject(raw);require(j.getInt("schema_version")==1&&j.getString("status")=="completed")
            val r=CognitionRunSummary(j.getString("run_id"),j.getString("date"),j.getInt("questionnaire_version"),j.getInt("answer_version"),j.getInt("total"),j.getInt("fact"),j.getInt("inference"),j.getInt("unknown"),j.getInt("initial"),j.getInt("changed"),j.getInt("unchanged"),j.getInt("proposal_count"),j.getString("coverage"))
            require(r.q>0&&r.a>0&&r.total in 2..200&&r.runId.isNotBlank()&&r.coverage.isNotBlank())
            require(listOf(r.fact,r.inference,r.unknown,r.initial,r.changed,r.unchanged,r.proposals).all{it in 0..r.total})
            require(r.fact+r.inference+r.unknown==r.total&&r.initial+r.changed+r.unchanged==r.total)
            return r
        }
    }
    fun display()="问卷 V"+q+"  ·  答案 V"+a+"\n"+date+" · "+runId+"\n\n已处理 "+total+" / "+total+"（含附加题）\n明确事实 "+fact+" · 推断 "+inference+" · 未知 "+unknown+"\n首次 "+initial+" · 有变化 "+changed+" · 无变化 "+unchanged+"\n附加题建议 "+proposals+" 项\n\n覆盖范围："+coverage+"\n\n完成表示本轮已作答，不代表所有结论正确。My Dev 不读取个人答案；在 My Think 查看详情。"
}
