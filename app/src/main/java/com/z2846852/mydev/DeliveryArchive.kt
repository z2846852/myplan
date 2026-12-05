package com.z2846852.mydev

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

internal enum class ArchiveKind(val caption:String) {
    FEATURE("需求已完成"), BUG("Bug 修复已完成"), OPEN("遗留需求"), CHECK("待核对")
}

internal data class ArchiveEntry(
    val key:String, val repo:String, val title:String, val day:String, val kind:ArchiveKind,
    val badge:String, val urls:List<String>
) {
    fun json()=JSONObject().put("key",key).put("repo",repo).put("title",title).put("day",day)
        .put("kind",kind.name).put("badge",badge).put("urls",JSONArray(urls))
    companion object {
        fun read(j:JSONObject)=ArchiveEntry(j.getString("key"),j.getString("repo"),j.getString("title"),
            j.getString("day"),ArchiveKind.valueOf(j.getString("kind")),j.getString("badge"),
            j.getJSONArray("urls").let{a->(0 until a.length()).map{a.getString(it)}})
    }
}

internal data class CalendarDay(val day:String,val count:Int,val level:Int)
internal object DeliveryArchive {
    val personal=setOf("mydiary","myhealthdata")
    private val fix=Regex("""^(?:fix(?:\([^)]*\))?!?\s*:|(?:fix(?:es|ed)?|hotfix|bugfix|repair|regression)\b|修复|修正|修补|解决.{0,24}(?:失败|崩溃|异常|错误|问题)|纠正|补救)""",RegexOption.IGNORE_CASE)
    private val feature=Regex("""^(?:feat(?:\([^)]*\))?!?\s*:|(?:feature|add(?:s|ed)?|implement(?:ed)?|support|introduce|enable|improve|enhance|refactor|reuse|share|polish|publish)\b|新增|增加|添加|支持|实现|接入|重构|优化|改进|统一)""",RegexOption.IGNORE_CASE)
    private val nonDelivery=Regex("""^(?:docs?|test|ci|chore|build|style|data|sync|release|perf)(?:\([^)]*\))?!?\s*:|^(?:merge\b|revert\b|bump\b|release\b|initial commit)""",RegexOption.IGNORE_CASE)
    private val closing=Regex("""(?im)\b(?:close[sd]?|fix(?:es|ed)?|resolve[sd]?)\s+(?:https://github\.com/[\w.-]+/[\w.-]+/issues/|[\w.-]+/[\w.-]+#|#)(\d+)""")
    private val endingNumber=Regex("""\s+\(#(\d+)\)$""")
    private val bugLabels=setOf("bug","type:bug","type: bug","kind/bug","defect","regression","缺陷","bugfix")
    private val featureLabels=setOf("enhancement","feature","type:feature","type: feature","kind/feature","需求","新功能","改进")
    fun rows(a:JSONArray)=(0 until a.length()).map{a.getJSONObject(it)}
    fun value(j:JSONObject, field:String)=if(j.isNull(field))"" else j.optString(field)
    fun key(repo:String)=repo.lowercase(Locale.ROOT)
    fun forAccount(repo:String,owner:String,excluded:Set<String>)=
        ArchivePath.validRepo(repo)&&repo.substringBefore('/').equals(owner,true)&&
            repo.substringAfter('/').lowercase(Locale.ROOT) !in personal&&key(repo) !in excluded
    fun title(raw:String)=raw.lineSequence().firstOrNull().orEmpty().trim().take(400)
    fun classify(raw:String, labels:Set<String> = emptySet()):ArchiveKind {
        val t=title(raw).replace(Regex("""^(?:\[[^\]\r\n]{1,30}\]\s*)+"""),"")
        if(nonDelivery.containsMatchIn(t))return ArchiveKind.CHECK
        val hint=labels.map{it.trim().lowercase(Locale.ROOT)}.toSet()
        if(raw.contains("[BUG]",true)||raw.contains("[FIX]",true)||fix.containsMatchIn(t)||hint.any{it in bugLabels})return ArchiveKind.BUG
        if(feature.containsMatchIn(t)||hint.any{it in featureLabels})return ArchiveKind.FEATURE
        return ArchiveKind.CHECK
    }
    fun day(text:String)=text.take(10).takeIf{runCatching{LocalDate.parse(it)}.isSuccess}.orEmpty()
    private fun url(repo:String, suffix:String)="https://github.com/$repo/$suffix"
    private fun id(repo:String,type:String,suffix:String)="${key(repo)}:$type:$suffix"

    fun issue(repo:String,j:JSONObject):ArchiveEntry?{
        val n=j.getInt("number");require(n>0)
        val original=title(j.optString("title")).ifBlank{"#$n"}
        val labels=j.optJSONArray("labels")?.let(::rows).orEmpty().map{it.optString("name")}.toSet()
        val type=classify(original,labels)
        val refs=mutableListOf<String>()
        val pr=j.optJSONObject("pull_request")
        val (status,date,kind)=if(pr!=null){
            val merged=value(pr,"merged_at")
            if(merged.isEmpty())return null
            val body=value(j,"body")
            closing.findAll(body).filter{m->
                val target=m.value.substringAfter(' ').trim()
                target.startsWith("#")||target.startsWith("$repo#",true)||target.startsWith(url(repo,"issues/"),true)
            }.map{url(repo,"issues/"+it.groupValues[1])}.distinct().forEach{refs.add(it)}
            Triple("PR 已合并",merged,type)
        }else if(j.optString("state")=="open")Triple("Issue 未关闭",value(j,"created_at"),ArchiveKind.OPEN)
        else when(j.optString("state_reason")){
            "completed"->Triple("Issue 按完成关闭",value(j,"closed_at"),type)
            "not_planned","duplicate"->Triple("关闭（未计划或重复）",value(j,"closed_at"),ArchiveKind.CHECK)
            else->Triple("Issue 已关闭，原因不明",value(j,"closed_at"),ArchiveKind.CHECK)
        }
        val folder=if(pr==null)"issues" else "pull"
        return ArchiveEntry(id(repo,folder,n.toString()),repo,original,day(date),kind,status,
            listOf(url(repo,"$folder/$n"))+refs)
    }

    fun commit(repo:String,sha:String,message:String,date:String,parentCount:Int,mergedPrs:Set<Int>):ArchiveEntry?{
        if(!sha.matches(Regex("[0-9a-f]{40}"))||parentCount>1)return null
        val t=title(message)
        if(t.isEmpty()||nonDelivery.containsMatchIn(t))return null
        val associated=endingNumber.find(t)?.groupValues?.get(1)?.toIntOrNull()
        val refs=mutableListOf(url(repo,"commit/$sha"))
        if(associated in mergedPrs)refs.add(url(repo,"pull/$associated"))
        closing.findAll(message).filter{m->m.value.substringAfter(' ').trim().startsWith("#")}
            .map{url(repo,"issues/"+it.groupValues[1])}.distinct().forEach{refs.add(it)}
        val kind=classify(t)
        return ArchiveEntry(id(repo,"commit",sha),repo,t,day(date),kind,
            if(kind==ArchiveKind.CHECK)"默认分支提交，语义待核对" else "默认分支已合入 · 未证明出包",refs)
    }

    fun formal(repo:String,row:EditableRequirement):ArchiveEntry {
        return ArchiveEntry(id(repo,"ar",row.id),repo,"${row.id} · ${row.requirement}".take(450),"",ArchiveKind.CHECK,
            "正式需求表 · 不从测试覆盖推定状态", listOf(url(repo,"blob/HEAD/docs/REQUIREMENTS.md")))
    }

    fun windowFormal(repo:String,j:JSONObject):ArchiveEntry{
        val rawId=j.getString("id")
        require(rawId.matches(Regex("[A-Z][A-Z0-9_-]*-[0-9]+")))
        val state=j.optString("status")
        val text=j.getString("requirement")
        val kind=when(state){
            "开发中","待开发","未开始","进行中"->ArchiveKind.OPEN
            "已完成","Windows本机合成验收通过"->if(classify(text)==ArchiveKind.BUG)ArchiveKind.BUG else ArchiveKind.FEATURE
            else->ArchiveKind.CHECK
        }
        val source=listOf(url(repo,"blob/HEAD/docs/requirements.json"))
        val issues=j.optString("issues").split(',').mapNotNull{it.trim().toIntOrNull()}.filter{it>0}
        val prs=Regex("""PR\s*#(\d+)""").findAll(j.optString("evidence")).map{it.groupValues[1]}.toList()
        return ArchiveEntry(id(repo,"legacy-ar",rawId),repo,rawId+" · "+title(text),"",kind,
            if(state=="Windows本机合成验收通过")"合成测试通过 · 非用户验收" else "旧需求表 · "+state.ifBlank{"状态未标记"},
            (source+issues.map{url(repo,"issues/$it")}+prs.map{url(repo,"pull/$it")}).distinct())
    }

    fun sourceDocument(repo:String,path:String,title:String)=ArchiveEntry(id(repo,"document",path),repo,title,"",
        ArchiveKind.CHECK,"旧需求文档 · 状态以结构化需求表为准",listOf(url(repo,"blob/HEAD/"+path)))

    fun feedback(repo:String,j:JSONObject,legacy:Boolean):ArchiveEntry{
        val status=j.optString("status").uppercase(Locale.ROOT)
        val t=title(j.getString("text"))
        val done=status in setOf("ACCEPTED","DONE","PENDING_ACCEPTANCE")
        val id=j.getString("id")
        val refs=j.optJSONArray("refs")?.let{a->(0 until a.length()).map{a.optString(it)}}.orEmpty()
            .filter{it.matches(Regex("""https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/(?:commit/[a-f0-9]{40}|issues/\d+|pull/\d+|releases/tag/[\w.-]+)"""))}.distinct()
        val kind=if(done)classify(t).let { if(it==ArchiveKind.CHECK&&status=="ACCEPTED")ArchiveKind.FEATURE else it }
            else if(status in setOf("READY","IN_PROGRESS","PENDING_INTERVENTION","BLOCKED","NEEDS_DECISION","PENDING_APPROVAL"))ArchiveKind.OPEN
            else ArchiveKind.CHECK
        val badge=when(status){
            "ACCEPTED"->"My Dev 已验收"
            "PENDING_ACCEPTANCE","DONE"->"已交付 · 未验收"
            "READY"->"未开始"
            "IN_PROGRESS"->"进行中"
            else->if(legacy)"旧反馈 · $status" else "中央反馈 · $status"
        }
        return ArchiveEntry("fb:$id",repo,t,day(value(j,"updated_at").ifBlank{value(j,"created_at")}),kind,badge,refs)
    }

    /** Only merge explicitly linked evidence; open issues are never silently closed. */
    fun reconcile(entries:List<ArchiveEntry>):List<ArchiveEntry>{
        val rows=entries.distinctBy{it.key}
        val byPrimary=rows.filter{it.key.contains(":issues:")||it.key.contains(":pull:")||it.key.contains(":commit:")}
            .associateBy{it.urls.firstOrNull()}
        val redirects=mutableMapOf<String,String>()
        for(e in rows){
            val preferred=e.urls.asSequence().mapNotNull{byPrimary[it]}.filter{it.key!=e.key&&key(it.repo)==key(e.repo)}
            when{
                e.key.startsWith("fb:")&&e.kind in setOf(ArchiveKind.FEATURE,ArchiveKind.BUG)->
                    preferred.filter{it.kind!=ArchiveKind.OPEN&&!it.badge.startsWith("关闭")}.forEach{redirects.putIfAbsent(it.key,e.key)}
                e.key.contains(":pull:")->
                    preferred.filter{it.key.contains(":issues:")&&it.badge=="Issue 按完成关闭"}.forEach{redirects.putIfAbsent(e.key,it.key)}
                e.key.contains(":commit:")->
                    preferred.filter{it.key.contains(":pull:")||it.badge=="Issue 按完成关闭"}.forEach{redirects.putIfAbsent(e.key,it.key)}
            }
        }
        val keyed=rows.associateBy{it.key}
        fun root(e:ArchiveEntry):String {
            var k=e.key
            repeat(5){k=redirects[k]?:return k}
            return e.key
        }
        return rows.groupBy(::root).map{(k,part)->
            val p=keyed.getValue(k)
            val kind=if(p.kind==ArchiveKind.CHECK&&!p.badge.startsWith("关闭"))
                part.firstOrNull{it.kind in setOf(ArchiveKind.BUG,ArchiveKind.FEATURE)}?.kind?:p.kind else p.kind
            p.copy(kind=kind,urls=part.flatMap{it.urls}.distinct())
        }.sortedWith(compareByDescending<ArchiveEntry>{it.day}.thenBy{it.repo}.thenBy{it.key})
    }

    fun calendar(json:JSONObject):List<CalendarDay>{
        require((json.optJSONArray("errors")?.length() ?: 0)==0){"GitHub 未返回贡献日历；检查 PAT 权限"}
        val weeks=json.getJSONObject("data").getJSONObject("user").getJSONObject("contributionsCollection")
            .getJSONObject("contributionCalendar").getJSONArray("weeks")
        return rows(weeks).flatMap{rows(it.getJSONArray("contributionDays"))}.mapNotNull{
            val date=day(it.optString("date"));val count=it.optInt("contributionCount",-1)
            if(date.isEmpty()||count<0)null else CalendarDay(date,count,
                when(it.optString("contributionLevel")){"FIRST_QUARTILE"->1;"SECOND_QUARTILE"->2;"THIRD_QUARTILE"->3;"FOURTH_QUARTILE"->4;else->if(count>0)1 else 0})
        }.distinctBy{it.day}.sortedBy{it.day}.also{require(it.isNotEmpty()){"GitHub 没有返回日期"}}
    }
}
