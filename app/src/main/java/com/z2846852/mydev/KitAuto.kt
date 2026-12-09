package com.z2846852.mydev

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.z2846852.mykit.GitHubClient
import com.z2846852.mykit.SecureStore
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal object KitAutoPolicy {
    const val OWNER="z2846852"
    val core=setOf("updater","calendar","storage","upload","requirements","git-diff")
    data class Targets(val automatic:Map<String,Set<String>>,val blocked:List<String>)
    fun targets(snapshot:KitSnapshot,allowed:JSONObject):Targets{
        val targets=linkedMapOf<String,Set<String>>()
        val blocked=mutableListOf<String>()
        for(row in snapshot.rows){
            val name=row.repo.substringAfter('/')
            val rules=allowed.optJSONObject(name)?.optJSONObject("groups")
            val registered=row.repo=="$OWNER/$name"&&KitDistributionPolicy.eligible(name)
            val safe=linkedSetOf<String>()
            for(g in row.groups.filter{it.name in core}){
                if(g.state==KitState.OUTDATED&&registered&&rules?.has(g.name)==true)safe.add(g.name)
                else if(g.state in setOf(KitState.OUTDATED,KitState.CONFLICT))blocked.add("$name/${g.name}")
            }
            if(safe.isNotEmpty())targets[row.repo]=safe
        }
        return Targets(targets,blocked)
    }
    fun manualTargets(snapshot:KitSnapshot,allowed:JSONObject):Map<String,Set<String>>{
        val targets=targets(snapshot,allowed).automatic.mapValues{it.value.toMutableSet()}.toMutableMap()
        for(row in snapshot.rows){
            val name=row.repo.substringAfter('/')
            if(name !in KitDistributionPolicy.usageHosts||row.repo!="$OWNER/$name")continue
            val usage=row.groups.firstOrNull{it.name==KitDistributionPolicy.USAGE&&it.state==KitState.OUTDATED}?:continue
            val rule=allowed.optJSONObject(name)?.optJSONObject("groups")?.optJSONObject(usage.name)?:continue
            if(KitDistributionPolicy.reviewedUsage(rule,usage.desiredBlobs))
                targets.getOrPut(row.repo){linkedSetOf()}.add(usage.name)
        }
        return targets
    }
    fun compatibleDescendant(comparison:JSONObject,protectedPaths:Set<String>):Boolean{
        if(comparison.optString("status")!="ahead")return false
        val files=comparison.optJSONArray("files")?:return false
        // GitHub caps Compare's file listing; incomplete evidence is never a green release.
        if(files.length()>=300)return false
        return KitDistributionPolicy.list(files).none{
            it.optString("filename") in protectedPaths||it.optString("previous_filename") in protectedPaths
        }
    }
    fun stage(hasRun:Boolean,aw:String,conclusion:String):String=when{
        !hasRun->"未看到对应出包"
        aw!="completed"->"出包排队/进行中"
        conclusion=="success"->"出包成功，待核验发布"
        conclusion=="failure"->"出包失败"
        else->"出包${if(conclusion=="cancelled")"已取消" else "未完成"}"
    }
}

/** My Plan's device vault is the only write credential in this flow. */
internal object KitAuto {
    const val PERIODIC=412816
    const val SOON=412817
    private const val MIN_MS=300_000L
    private const val RECHECK_MS=6*60*60_000L
    val writeLock=Any()
    private fun state(context:Context)=context.getSharedPreferences("kit_auto_v1",Context.MODE_PRIVATE)
    private fun settings(context:Context)=context.getSharedPreferences("dev",Context.MODE_PRIVATE)
    private fun owner(context:Context)=settings(context).getString("owner",KitAutoPolicy.OWNER).orEmpty()
    fun enabled(context:Context)=owner(context)==KitAutoPolicy.OWNER&&state(context).getBoolean("enabled",true)
    fun setEnabled(context:Context,value:Boolean){
        state(context).edit().putBoolean("enabled",value).apply();ensure(context)
    }
    fun ensure(context:Context){
        val s=context.getSystemService(JobScheduler::class.java)
        if(!enabled(context)){s.cancel(PERIODIC);s.cancel(SOON);return}
        val component=ComponentName(context,KitAutoJob::class.java)
        if(s.getPendingJob(PERIODIC)==null)s.schedule(JobInfo.Builder(PERIODIC,component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(30*60_000L).setPersisted(true).build())
        val last=state(context).getLong("attempt",0)
        if(System.currentTimeMillis()-last>=MIN_MS&&s.getPendingJob(SOON)==null)s.schedule(JobInfo.Builder(SOON,component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(1000).build())
    }
    fun requestNow(context:Context){
        if(!enabled(context))return
        state(context).edit().putLong("attempt",0L).commit()
        ensure(context)
    }
    fun prefs(context:Context)=state(context)
    fun summary(c:Context):String{
        val p=state(c)
        val last=p.getLong("attempt",0)
        val date=if(last==0L)"尚未检查" else java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(last))
        return (if(enabled(c))"基础组件自动分发已开启" else "基础组件自动分发已关闭")+
            " · "+date+p.getString("summary","").orEmpty().let{if(it.isBlank())"" else "\n"+it}
    }

    private data class Host(val apk:String,val workflow:String,val pkg:String)
    private val hosts=mapOf(
        "myplan" to Host("MyDev-release.apk","build.yml","com.z2846852.mydev"),
        "mythink" to Host("MyThink-release.apk","build.yml","com.z2846852.mysoul"),
        "dual-sub-replay" to Host("DualSub-Replay.apk","personal-fast-apk.yml","com.z2846852.dualsubreplay"),
        "mywork" to Host("BodyTrace-release.apk","android.yml","com.z2846852.bodytrace"),
        "tablegame" to Host("TableGame-release.apk","android.yml","com.gamenest.app"),
        "bettergame" to Host("better-game-lab.apk","android.yml","com.z2846852.better"),
        "aw-android" to Host("ActivityWatch-personal.apk","build.yml","net.activitywatch.android"))
    private fun receipts(c:Context)=runCatching{JSONObject(state(c).getString("receipts","{}")?:"{}")}.getOrDefault(JSONObject())
    fun record(c:Context,repo:String,sha:String,source:String){
        if(!KitDistributionPolicy.validSha(sha)||!KitDistributionPolicy.validSha(source))return
        val all=receipts(c)
        all.put(repo,JSONObject().put("commit",sha).put("source",source).put("stage","等待对应出包"))
        state(c).edit().putString("receipts",all.toString()).commit()
    }
    fun status(c:Context,repo:String):String{
        val r=receipts(c).optJSONObject(repo)
        val pkg=hosts[repo.substringAfter('/')]?.pkg
        val version=pkg?.let{runCatching{c.packageManager.getPackageInfo(it,0).versionName}.getOrNull()}
        val install=version?.let{"手机已装 "+it}?:"手机安装未知"
        if(r==null)return install
        val release=r.optString("release")
        val stage=if(release.isBlank())r.optString("stage","待核对") else "已发布 "+release
        return "分发 "+r.optString("commit").take(8)+" · "+stage+" · "+install
    }
    private fun releaseStage(c:Context,token:String,repo:String,row:JSONObject):JSONObject{
        val host=hosts[repo.substringAfter('/')]?:return row
        val sha=row.getString("commit")
        val client=GitHubClient(c,repo)
        fun get(p:String)=client.getJson(p,token,1_600_000)
        val release=try{get("/releases/latest")}catch(e:GitHubClient.HttpError){if(e.status==404)null else throw e}
        if(release!=null&&!release.optBoolean("draft")&&!release.optBoolean("prerelease")){
            val tag=release.optString("tag_name")
            val assets=release.optJSONArray("assets")
            val signed=assets!=null&&KitDistributionPolicy.list(assets).any{
                it.optString("name")==host.apk&&it.optString("state")=="uploaded"&&it.optLong("size")>0
            }
            if(signed&&tag.matches(Regex(if(repo.endsWith("/aw-android"))"personal-v1\\.[0-9]+" else "v[0-9]+(?:\\.[0-9]+){1,3}"))){
                // Resolve the actual tag object; target_commitish can just be a mutable branch name.
                var ref=get("/git/ref/tags/"+tag).getJSONObject("object")
                repeat(3){if(ref.optString("type")=="tag"&&KitDistributionPolicy.validSha(ref.optString("sha")))
                    ref=get("/git/tags/"+ref.getString("sha")).getJSONObject("object")}
                val built=ref.optString("sha")
                if(ref.optString("type")=="commit"&&KitDistributionPolicy.validSha(built)){
                    val scope=c.assets.open("kit-distribution-allowlist.json").bufferedReader().use{JSONObject(it.readText())}
                        .getJSONObject(repo.substringAfter('/')).getJSONObject("groups")
                    val destinations=scope.keys().asSequence().flatMap{group->
                        KitDistributionPolicy.list(scope.getJSONObject(group).getJSONArray("files"))
                            .asSequence().map{it.getString("destination")}
                    }.toSet()+setOf("mykit-components.lock.json","mykit-update.lock.json","mykit-calendar.lock.json","mykit-feature-usage.lock.json","mykit.lock")
                    val covered=sha==built||KitAutoPolicy.compatibleDescendant(get("/compare/$sha...$built"),destinations)
                    if(covered)return row.put("release",tag).put("stage","包已发布")
                }
            }
        }
        val runs=get("/actions/workflows/${host.workflow}/runs?head_sha=$sha&per_page=5").optJSONArray("workflow_runs")
        val run=runs?.let(KitDistributionPolicy::list)?.firstOrNull{it.optString("head_sha")==sha}
        return row.put("stage",KitAutoPolicy.stage(run!=null,run?.optString("status").orEmpty(),run?.optString("conclusion").orEmpty()))
    }
    fun run(context:Context,active:()->Boolean){
        val p=state(context)
        if(!active()||!enabled(context))return
        val now=System.currentTimeMillis()
        if(now-p.getLong("attempt",0)<MIN_MS)return
        p.edit().putLong("attempt",now).commit()
        val token=runCatching{SecureStore(context,"dev_vault","dev_token_v1").read("pat").orEmpty()}.getOrDefault("")
        if(token.isBlank()){p.edit().putString("summary","缺少本机 PAT，未分发").apply();return}
        val excluded=settings(context).getStringSet(BulkRefreshPolicy.preferenceKey(KitAutoPolicy.OWNER),emptySet()).orEmpty()
        val normalized=BulkRefreshPolicy.migrationExclusions(KitAutoPolicy.OWNER,excluded,false)
        fun allowed()=active()&&enabled(context)&&!Thread.currentThread().isInterrupted
        try{
            val source=GitHubClient(context,KitDistributionPolicy.SOURCE).getJson("/git/ref/heads/main",token,100_000)
                .getJSONObject("object").getString("sha")
            require(KitDistributionPolicy.validSha(source))
            val shouldInspect=source!=p.getString("seen","")||now-p.getLong("check",0)>=RECHECK_MS||
                KitCache(context).get(KitAutoPolicy.OWNER)==null
            if(shouldInspect&&allowed()){
                val approval=context.assets.open("kit-distribution-allowlist.json").bufferedReader().use{JSONObject(it.readText())}
                val snapshot=KitDependencies(context,token).inspect(normalized)
                require(snapshot.sha==source){"源版本已变化；下次重查"}
                KitCache(context).put(KitAutoPolicy.OWNER,CachedKit(snapshot,System.currentTimeMillis()))
                val targets=KitAutoPolicy.targets(snapshot,approval)
                var failures=0
                var writes=0
                if(targets.automatic.isNotEmpty()&&allowed())synchronized(writeLock){
                    if(allowed()) KitWorkflow(context,token).syncOwners(targets.automatic.keys.toList(),source,targets.automatic,
                        receipt={repo,result->result.fold({sha->if(sha!=null){record(context,repo,sha,source);writes++}},{failures++})},
                        mayPublish=::allowed,progress={_,_->})
                }
                if(allowed()){
                    if(writes>0)runCatching{KitDependencies(context,token).inspect(normalized)}.onSuccess{
                        KitCache(context).put(KitAutoPolicy.OWNER,CachedKit(it,System.currentTimeMillis()))
                    }
                    val pending=targets.blocked.size
                    val line=if(writes==0&&pending==0&&failures==0)"未发现需分发的基础组件"
                        else "源码提交 $writes 个 · 失败 $failures · 需检查 $pending"+targets.blocked.take(4).let{if(it.isEmpty())"" else "："+it.joinToString("、")}
                    val edit=p.edit().putString("summary",line)
                    val incomplete=snapshot.rows.any{r->BulkRefreshPolicy.key(r.repo) !in normalized&&
                        r.groups.any{it.name in KitAutoPolicy.core&&it.state==KitState.UNKNOWN}}
                    if(failures==0&&!incomplete)edit.putString("seen",source).putLong("check",now)
                    edit.commit()
                }
            }
            if(allowed())synchronized(writeLock){
                val all=receipts(context)
                for(repo in all.keys().asSequence().toList()){
                    if(!allowed())break
                    val row=all.getJSONObject(repo)
                    if(row.optString("release").isNotBlank()||BulkRefreshPolicy.key(repo) in normalized)continue
                    val updated=runCatching{releaseStage(context,token,repo,row)}.getOrElse{
                        row.put("stage","发布状态暂不可读")
                    }
                    all.put(repo,updated)
                }
                p.edit().putString("receipts",all.toString()).commit()
            }
        }catch(e:Exception){if(allowed())p.edit().putString("summary",when(e){
            is GitHubClient.HttpError->"GitHub HTTP ${e.status}，未确认分发"
            else->"检查未完成，下次重试"
        }).apply()}
    }
}

internal class KitAutoJob:JobService(){
    private val io=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var current:JobParameters?=null
    private var task:Future<*>?=null
    override fun onStartJob(params:JobParameters):Boolean{
        if(!KitAuto.enabled(this)||current!=null)return false
        current=params
        task=io.submit{
            try{KitAuto.run(applicationContext){current===params}}
            finally{main.post{if(current===params){current=null;jobFinished(params,false)}}}
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        if(current===params){current=null;task?.cancel(true)}
        return false
    }
    override fun onDestroy(){current=null;task?.cancel(true);io.shutdownNow();super.onDestroy()}
}
