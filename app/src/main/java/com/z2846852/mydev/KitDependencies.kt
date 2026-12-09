package com.z2846852.mydev

import android.content.Context
import android.util.Base64
import com.z2846852.mykit.GitHubClient
import org.json.JSONObject
import java.security.MessageDigest

internal enum class KitState(val symbol:String,val label:String){
    CURRENT("✓","最新"),OUTDATED("↑","可更新"),CONFLICT("!","冲突"),MANUAL("◇","人工审核"),UNKNOWN("?","未知")
}
internal data class KitGroup(val name:String,val state:KitState,val detail:String,val desiredBlobs:Map<String,String> = emptyMap())

internal object KitGitColumn {
    const val KEY="git"
    val children=linkedMapOf("updater" to "更新","upload" to "上传","git-diff" to "Diff")
    data class Status(val symbol:String,val label:String,val state:KitState?)
    fun of(groups:List<KitGroup>,distributable:Set<String>):Status{
        val states=groups.filter{it.name in children}
        val conflict=states.any{it.state==KitState.CONFLICT}
        val ready=states.any{it.state==KitState.OUTDATED&&it.name in distributable}
        val manual=states.any{it.state==KitState.MANUAL||(it.state==KitState.OUTDATED&&it.name !in distributable)}
        val unknown=states.any{it.state==KitState.UNKNOWN}
        val prefix=listOfNotNull(if(conflict)"冲突" else null,if(ready)"可分发" else null,if(manual)"需审核" else null,if(unknown)"未知" else null)
        return when{
            ready&&conflict->Status("! ↑",prefix.joinToString("、"),KitState.CONFLICT)
            conflict->Status("!",prefix.joinToString("、"),KitState.CONFLICT)
            ready->Status("↑",prefix.joinToString("、"),KitState.OUTDATED)
            manual->Status("◇",prefix.joinToString("、"),KitState.MANUAL)
            unknown->Status("?",prefix.joinToString("、"),KitState.UNKNOWN)
            states.isNotEmpty()->Status("✓","已接入子项一致",KitState.CURRENT)
            else->Status("—","未接入／未登记",null)
        }
    }
    fun details(groups:List<KitGroup>,distributable:Set<String>):String=
        children.entries.joinToString("\n\n"){(key,title)->
            val g=groups.firstOrNull{it.name==key}
            val summary=of(listOfNotNull(g),distributable)
            title+" · "+summary.symbol+" "+summary.label+(g?.detail?.takeIf{it.isNotBlank()}?.let{"\n"+it}?:"")
        }
}
internal data class KitRepo(val repo:String,val groups:List<KitGroup>)
internal data class KitSnapshot(val sha:String,val rows:List<KitRepo>){
    fun visible(excluded:Set<String>):KitSnapshot {
        val keys=excluded.map{BulkRefreshPolicy.key(it)}.toSet()
        return copy(rows=rows.filterNot{BulkRefreshPolicy.key(it.repo) in keys})
    }
}
internal object KitCompare {
    fun state(actual:String?,desired:String,baseline:String,overlay:String?=null):KitState=when{
        actual==desired->KitState.CURRENT
        overlay!=null&&actual==overlay->KitState.MANUAL
        actual==null||actual!=baseline->KitState.CONFLICT
        else->KitState.OUTDATED
    }
    fun aggregate(states:List<KitState>):KitState=when{
        KitState.CONFLICT in states->KitState.CONFLICT
        KitState.UNKNOWN in states||states.isEmpty()->KitState.UNKNOWN
        KitState.MANUAL in states->KitState.MANUAL
        KitState.OUTDATED in states->KitState.OUTDATED
        else->KitState.CURRENT
    }
    fun blobSha(data:ByteArray):String{
        val md=MessageDigest.getInstance("SHA-1")
        md.update(("blob "+data.size+"\u0000").toByteArray(Charsets.UTF_8))
        return md.digest(data).joinToString(""){String.format(java.util.Locale.ROOT,"%02x",it.toInt() and 255)}
    }
}
internal data class KitInspectionProgress(
    val phase:String, val completed:Int=0, val total:Int=0, val results:List<String> = emptyList(),
    val active:Boolean=true, val elapsedMs:Long=0
) {
    fun summary():String{
        val spent=(elapsedMs.coerceAtLeast(0)+500)/1000
        val rest=if(total>0)" · 已处理 $completed/$total，剩余 ${(total-completed).coerceAtLeast(0)}" else ""
        return "$phase$rest · ${spent}秒"
    }
}
internal class KitDependencies(private val context:Context,private val token:String){
    private val kit="z2846852/mykit"
    private fun api(repo:String,path:String)=GitHubClient(context,repo).getJson(path,token,16_000_000)
    private fun head(repo:String,branch:String):String=api(repo,"/git/ref/heads/"+branch).getJSONObject("object").getString("sha").also{require(it.matches(Regex("[a-f0-9]{40}")))}
    private fun tree(repo:String,sha:String):Map<String,String>{
        val obj=api(repo,"/git/trees/"+sha+"?recursive=1")
        require(!obj.optBoolean("truncated")){"文件树不完整"}
        val a=obj.getJSONArray("tree")
        return (0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("type")=="blob"}.associate{it.getString("path") to it.getString("sha")}
    }
    private fun content(repo:String,path:String,sha:String):String{
        require(!path.startsWith("/")&&!path.split('/').contains(".."))
        val obj=api(repo,"/contents/"+path+"?ref="+sha)
        require(obj.getString("encoding")=="base64"&&obj.getString("type")=="file")
        return String(Base64.decode(obj.getString("content"),Base64.DEFAULT),Charsets.UTF_8)
    }
    fun inspect(excluded:Set<String>, onProgress:(KitInspectionProgress)->Unit={}):KitSnapshot{
        val started=android.os.SystemClock.elapsedRealtime()
        val notes=mutableListOf<String>()
        var total=0
        fun report(phase:String,active:Boolean=true){
            onProgress(KitInspectionProgress(phase,notes.size,total,notes.toList(),active,android.os.SystemClock.elapsedRealtime()-started))
        }
        val hidden=excluded.map{BulkRefreshPolicy.key(it)}.toSet()
        try {
        report("读取 My Kit 主分支")
        val sha=head(kit,"main")
        report("读取组件登记清单")
        val registry=JSONObject(content(kit,"dependencies/hosts.json",sha))
        require(registry.getInt("schema")==1&&registry.getString("source")==kit)
        val hosts=registry.getJSONObject("hosts")
        total=hosts.length()
        report("读取 My Kit 文件版本")
        val upstream=tree(kit,sha)
        val rendered=mutableMapOf<String,String>()
        val templates=mutableMapOf<String,String>()
        val profiles by lazy{JSONObject(content(kit,"compat/legacy-native/profiles.json",sha))}
        fun desired(f:JSONObject):String{
            val source=f.getString("source")
            if(!f.has("profile"))return upstream[source]?:error("源文件缺失 "+source)
            val profile=f.getString("profile")
            return rendered.getOrPut(source+":"+profile){
                val p=profiles.getJSONObject(profile)
                val template=templates.getOrPut(source){content(kit,source,sha)}
                val result=Regex("@([A-Z_0-9]+)@").replace(template){p.getString(it.groupValues[1])}
                KitCompare.blobSha(result.toByteArray(Charsets.UTF_8))
            }
        }
        val rows=mutableListOf<KitRepo>()
        for(name in hosts.keys().asSequence().sorted()){
            require(name.matches(Regex("[A-Za-z0-9_.-]+"))&&name!="."&&name!="..")
            val repo="z2846852/"+name
            val h=hosts.getJSONObject(name)
            val gs=h.getJSONObject("groups")
            val groupNames=gs.keys().asSequence().toList()
            if(BulkRefreshPolicy.key(repo) in hidden){
                // Retain registry membership for local unhide without requesting the hidden host.
                rows.add(KitRepo(repo,groupNames.map{KitGroup(it,KitState.UNKNOWN,"隐藏期间未查询；手动刷新后更新")}))
                notes.add("$name · 已隐藏，未访问")
                report("$name · 已跳过")
                continue
            }
            val manualOnly=groupNames.all{(gs.getJSONObject(it).optJSONArray("files")?.length()?:0)==0}
            val local=if(manualOnly)null else runCatching{
                report("$name · 确认默认分支")
                val rev=head(repo,h.getString("branch"))
                report("$name · 读取文件版本")
                val files=tree(repo,rev)
                val lock=if("mykit-components.lock.json" in files){
                    report("$name · 读取组件锁定记录")
                    val j=JSONObject(content(repo,"mykit-components.lock.json",rev))
                    require(j.getInt("schema")==1&&j.getString("source")==kit)
                    j.getJSONObject("files")
                }else JSONObject()
                files to lock
            }
            if(!manualOnly)report("$name · 对比组件")
            val groups=groupNames.map{key->
                val spec=gs.getJSONObject(key)
                if((spec.optJSONArray("files")?.length()?:0)==0)KitGroup(key,KitState.MANUAL,spec.optString("manual","未登记可复制文件"))
                else try{
                    val (files,lock)=requireNotNull(local).getOrThrow()
                    val a=spec.getJSONArray("files");val states=mutableListOf<KitState>()
                    val detail=mutableListOf<String>();val desiredBlobs=linkedMapOf<String,String>()
                    for(i in 0 until a.length()){
                        val f=a.getJSONObject(i);val dest=f.getString("destination")
                        val actual=files[dest];val target=desired(f)
                        if(key=="feature-usage")desiredBlobs[dest]=target
                        val prior=lock.optJSONObject(dest)
                        val baseline=prior?.optString("sha")?.takeIf{it.isNotBlank()}?:f.getString("baseline")
                        val overlay=prior?.takeIf{it.optString("mode")=="local-overlay"&&it.optString("source")==f.getString("source")}
                            ?.optString("overlayBlobSha")?.takeIf{it.matches(Regex("[a-f0-9]{40}"))}
                        val state=KitCompare.state(actual,target,baseline,overlay);states.add(state)
                        val explanation=if(state!=KitState.MANUAL)"" else if(baseline==target)
                            "\n已登记的宿主补丁，原样保留" else "\n已登记的宿主补丁；MyKit 有新版，需人工合并"
                        detail.add(state.symbol+" "+dest+"\n当前："+(actual?.take(8)?:"缺失")+" → 目标："+target.take(8)+explanation)
                    }
                    val state=KitCompare.aggregate(states)
                    if(spec.has("manual"))KitGroup(key,KitState.MANUAL,"人工审核："+spec.getString("manual")+" · 实际比较："+state.label+"\n\n"+detail.joinToString("\n\n"))
                    else KitGroup(key,state,(if(key=="updater"&&name=="dual-sub-replay")"分发范围：DSRPATCH 解码核心；Replay 界面与更新编排保留宿主实现。\n\n" else if(key=="updater"&&name=="mywork")"分发范围：Java/WebView 兼容更新器及公共差分解码器。\n\n" else "")+detail.joinToString("\n\n"),desiredBlobs)
                }catch(e:Exception){KitGroup(key,KitState.UNKNOWN,e.message?:"读取失败")}
            }
            rows.add(KitRepo(repo,groups))
            val counts=groups.groupingBy{it.state}.eachCount()
            val stats=KitState.entries.mapNotNull{s->counts[s]?.let{"${s.label} $it"}}.joinToString(" · ")
            val why=groups.firstOrNull{it.state==KitState.UNKNOWN}?.detail?.lineSequence()?.firstOrNull()?.take(100)
            notes.add(listOfNotNull(name,stats,why).joinToString(" · "))
            report("$name · 已处理")
        }
        val failed=rows.filterNot{BulkRefreshPolicy.key(it.repo) in hidden}.count{r->r.groups.any{it.state==KitState.UNKNOWN}}
        report(if(failed==0)"依赖检查完成" else "检查完成 · $failed 个仓库未查全",false)
        return KitSnapshot(sha,rows)
        } catch(e:Exception) {
            report("依赖检查中止 · "+(e.message?:"读取失败").lineSequence().first().take(100),false)
            throw e
        }
    }
}
