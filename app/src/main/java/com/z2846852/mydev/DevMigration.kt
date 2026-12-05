package com.z2846852.mydev

import android.content.SharedPreferences
import org.json.JSONObject

/** Explicit allowlist. No PAT, archive, diary, media, or cache data is transferred. */
internal object DevMigration {
    private val repo="[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"
    private val draft=Regex("(requirement-draft|feedback-inbox)/"+repo)
    private val workflow=Regex(repo+"/(build|test)")
    private val order=Regex(repo+"/order")
    fun allowed(key:String,account:String)=key=="dev_sort_recent"||key=="dev_bulk_excluded/"+account.lowercase(java.util.Locale.ROOT)||draft.matches(key)||workflow.matches(key)||order.matches(key)
    fun decode(raw:String,account:String):Map<String,Any>{
        val root=JSONObject(raw)
        require(root.getInt("schema_version")==1&&root.getString("account").equals(account,true)){"迁移文件版本或账号不一致；请先设置原 GitHub 用户名"}
        val obj=root.getJSONObject("entries")
        val out=linkedMapOf<String,Any>()
        val keys=obj.keys()
        while(keys.hasNext()){
            val key=keys.next()
            require(allowed(key,account)){"迁移文件包含不允许的设置"}
            val value=obj.get(key)
            out[key]=when{
                draft.matches(key)->{
                    require(value is String){"草稿格式无效"}
                    val j=JSONObject(value)
                    j.getString("branch");val sha=j.getString("sha")
                    require(sha.isEmpty()||sha.matches(Regex("[0-9a-f]{40}"))){"草稿 SHA 无效"}
                    val original=j.getString("original");val edited=j.getString("edited")
                    if(key.startsWith("feedback-inbox/")){FeedbackInbox.document(original);FeedbackInbox.document(edited)}
                    value
                }
                workflow.matches(key)->{require(value is String&&value.matches(Regex("[0-9]*")));value}
                order.matches(key)->{val n=obj.getInt(key);require(n in -1..1);n}
                key=="dev_sort_recent"->{require(value is Boolean);value}
                else->{val a=obj.getJSONArray(key);(0 until a.length()).map{a.getString(it).also{v->require(v.matches(Regex(repo)))}}.toSet()}
            }
        }
        return out
    }
    fun apply(prefs:SharedPreferences,entries:Map<String,Any>):Int{
        val existing=prefs.all
        val conflicts=entries.keys.filter{it in existing&&existing[it]!=entries[it]}
        require(conflicts.isEmpty()){"存在 "+conflicts.size+" 项不同的本地配置或草稿，未覆盖；请先处理现有修改"}
        val edit=prefs.edit()
        for((key,value) in entries){
            when(value){
                is String->edit.putString(key,value)
                is Int->edit.putInt(key,value)
                is Boolean->edit.putBoolean(key,value)
                is Set<*>->edit.putStringSet(key,value.map{it as String}.toSet())
                else->error("不支持的迁移数据")
            }
        }
        check(edit.commit()){"本地保存失败"}
        return entries.size
    }
}
