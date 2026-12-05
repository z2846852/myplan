package com.z2846852.mydev

import android.content.Context
import com.z2846852.mykit.RequirementPreview
import com.z2846852.mykit.RequirementRow
import com.z2846852.mykit.RequirementSuite
import org.json.JSONArray
import org.json.JSONObject

internal data class RepoOverview(val release:LatestRelease?,val releaseError:String?,
    val build:Run?,val buildNote:String,val test:Run?,val testNote:String,
    val requirements:RequirementPreview?=null,val requirementsNote:String="未查询")
internal data class CachedRepo(val overview:RepoOverview,val checkedAt:Long)
internal data class RepoMeta(val name:String,val pushedAt:String,val branch:String)

/** Local display cache only; never included in GitHub sync. */
internal class DashboardCache(context:Context){
    private val prefs=context.getSharedPreferences("dashboard_cache_v1",Context.MODE_PRIVATE)
    fun clear(){prefs.edit().clear().apply()}
    fun repos(owner:String):List<RepoMeta>? {
        val value=prefs.getString("list/$owner",null)?:return null
        return runCatching{
            val a=JSONArray(value)
            (0 until a.length()).map{val j=a.getJSONObject(it);RepoMeta(j.getString("name"),j.optString("pushed"),j.optString("branch"))}
        }.getOrNull()
    }
    fun saveRepos(owner:String,rows:List<RepoMeta>){
        val a=JSONArray()
        rows.forEach{a.put(JSONObject().put("name",it.name).put("pushed",it.pushedAt).put("branch",it.branch))}
        prefs.edit().putString("list/$owner",a.toString()).apply()
    }
    fun get(repo:String):CachedRepo?{
        val raw=prefs.getString("row/$repo",null)?:return null
        return runCatching{
            val j=JSONObject(raw)
            fun run(key:String):Run?=j.optJSONObject(key)?.let{Run(it.optString("sha"),it.optString("status"),it.optString("conclusion"),it.optString("url"))}
            val release=j.optJSONObject("release")?.let{
                LatestRelease(it.getString("tag"),if(it.isNull("full"))null else it.getLong("full"),
                    if(it.isNull("delta"))null else it.getLong("delta"),it.optString("url"),
                    if(it.isNull("fullMax"))null else it.getLong("fullMax"),if(it.isNull("deltaMax"))null else it.getLong("deltaMax"))
            }
            val req=j.optJSONObject("requirements")?.let{v->
                fun objects(a:JSONArray)=(0 until a.length()).map{a.getJSONObject(it)}
                fun strings(a:JSONArray)=(0 until a.length()).map{a.getString(it)}
                RequirementPreview(objects(v.getJSONArray("rows")).map{r->RequirementRow(r.getString("id"),r.getString("requirement"),r.getString("acceptance"),r.getString("coverage"),r.getString("group"),r.getString("result"))},
                    strings(v.getJSONArray("columns")),objects(v.getJSONArray("suites")).map{r->RequirementSuite(r.getString("name"),strings(r.getJSONArray("results")),r.optString("link"))},v.optString("sha"),v.optString("note"))
            }
            CachedRepo(RepoOverview(release,j.optString("releaseError").takeIf{it.isNotBlank()},run("build"),j.optString("buildNote"),run("test"),j.optString("testNote"),req,j.optString("requirementsNote","未查询")),j.getLong("checkedAt"))
        }.getOrNull()
    }
    fun put(repo:String,row:CachedRepo){
        val o=row.overview
        fun run(r:Run?):Any=r?.let{JSONObject().put("sha",it.sha).put("status",it.status).put("conclusion",it.conclusion).put("url",it.url)}?:JSONObject.NULL
        val rel=o.release?.let{JSONObject().put("tag",it.tag).put("full",it.full?:JSONObject.NULL)
            .put("delta",it.delta?:JSONObject.NULL).put("url",it.url)
            .put("fullMax",it.fullMax?:JSONObject.NULL).put("deltaMax",it.deltaMax?:JSONObject.NULL)}?:JSONObject.NULL
        val req=o.requirements?.let{r->
            JSONObject().put("rows",JSONArray(r.rows.map{v->JSONObject().put("id",v.id).put("requirement",v.requirement).put("acceptance",v.acceptance).put("coverage",v.coverage).put("group",v.group).put("result",v.result)}))
                .put("columns",JSONArray(r.columns)).put("suites",JSONArray(r.suites.map{v->JSONObject().put("name",v.name).put("results",JSONArray(v.results)).put("link",v.link)}))
                .put("sha",r.sha).put("note",r.note)
        }?:JSONObject.NULL
        val j=JSONObject().put("requirements",req).put("requirementsNote",o.requirementsNote).put("release",rel).put("releaseError",o.releaseError.orEmpty())
            .put("build",run(o.build)).put("buildNote",o.buildNote).put("test",run(o.test)).put("testNote",o.testNote)
            .put("checkedAt",row.checkedAt)
        prefs.edit().putString("row/$repo",j.toString()).apply()
    }
}

/** Compare the visible values, not the run timestamps or unrelated metadata. */
internal data class RefreshOutcome(val changed:Map<String,String>,val errors:List<String>,val first:Boolean){
    fun summary():String {
        val parts=mutableListOf<String>()
        if(first)parts.add("首次读取")
        if(changed.isNotEmpty())parts.add(changed.values.joinToString(" · "))
        if(errors.isNotEmpty())parts.add("读取异常："+errors.joinToString("、"))
        return parts.joinToString(" · ").ifBlank{"无变化"}
    }
    companion object{
        fun compare(old:RepoOverview?,next:RepoOverview):RefreshOutcome{
            val changes=linkedMapOf<String,String>()
            val errors=mutableListOf<String>()
            fun diff(key:String,a:Any?,b:Any?){
                if(old!=null&&a!=b)changes[key]=key+" "+(a?:"—")+" → "+(b?:"—")
            }
            if(next.releaseError!=null)errors.add("版本") else {
                diff("版本",old?.release?.tag,next.release?.tag)
                diff("整包",old?.release?.full,next.release?.full)
                diff("差分",old?.release?.delta,next.release?.delta)
                diff("整包单附件",old?.release?.fullMax,next.release?.fullMax)
                diff("差分单附件",old?.release?.deltaMax,next.release?.deltaMax)
            }
            val build=DashboardStatus.runLabel(next.build,next.buildNote)
            val test=DashboardStatus.runLabel(next.test,next.testNote)
            if(next.buildNote=="读取失败")errors.add("出包") else diff("出包",old?.let{DashboardStatus.runLabel(it.build,it.buildNote)},build)
            if(next.testNote=="读取失败")errors.add("测试") else diff("测试",old?.let{DashboardStatus.runLabel(it.test,it.testNote)},test)
            if(next.requirementsNote=="读取失败")errors.add("需求") else diff("需求",old?.requirements?.pending,next.requirements?.pending)
            return RefreshOutcome(changes,errors,old==null)
        }
    }
}
