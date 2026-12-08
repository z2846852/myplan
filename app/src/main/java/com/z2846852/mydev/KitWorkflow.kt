package com.z2846852.mydev

import android.content.Context
import android.util.Base64
import com.z2846852.mykit.GitHubClient
import com.z2846852.mykit.GitHubRequestStats
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Exact reviewed export mappings; a registry change cannot silently enlarge public exports. */
internal object KitDistributionPolicy {
    const val SOURCE="z2846852/mykit"
    val hosts=setOf("myplan","mythink","mywork","tablegame","bettergame","aw-android","dual-sub-replay")
    const val USAGE="feature-usage"
    val usageHosts=setOf("mythink","mywork","dual-sub-replay")
    fun list(a:JSONArray):List<JSONObject> = (0 until a.length()).map{a.getJSONObject(it)}
    fun validSha(s:String)=s.matches(Regex("[a-f0-9]{40}"))
    fun approveGroup(spec:JSONObject,allowed:JSONObject){
        require(!spec.has("manual")){"组件需人工审核"}
        require(lockPath(spec)==lockPath(allowed)){"锁文件范围变化，需审核"}
        fun key(f:JSONObject)=listOf(f.getString("source"),f.getString("destination"),f.optString("profile",""))
        val actual=list(spec.getJSONArray("files"))
        val expected=list(allowed.getJSONArray("files"))
        require(actual.isNotEmpty()&&actual.size==expected.size&&actual.map(::key).toSet().size==actual.size&&actual.map(::key).toSet()==expected.map(::key).toSet()){"组件映射变化，需审核"}
        require(actual.all{validSha(it.getString("baseline"))}){"无效基线"}
    }
    fun lockPath(j:JSONObject)=if(j.isNull("legacyLock"))"" else j.getString("legacyLock")
    fun reviewedUsage(rule:JSONObject, blobs:Map<String,String>):Boolean=runCatching{
        val rows=list(rule.getJSONArray("files"))
        val pinned=rows.associate{it.getString("destination") to it.getString("reviewedBlob")}
        pinned.isNotEmpty()&&rows.size==pinned.size&&pinned.values.all(::validSha)&&pinned==blobs
    }.getOrDefault(false)
    fun eligible(name:String)=name in hosts
    fun branch(name:String):String=if(name=="aw-android")"master" else "main"
}

/** My Plan writes only explicitly selected hosts, using its existing device PAT.
 * Every host is one non-forced Git commit, including component and lock updates. */
internal class KitWorkflow(private val context:Context,private val token:String){
    companion object {
        const val PAGE="https://github.com/z2846852/myplan/actions"
        const val confirmation="只分发你选择的仓库。My Plan 使用本机 PAT，将固定快照中已核对且无冲突的组件和锁文件一次提交；源码同步不代表测试通过。各仓库仍由自己的工作流构建和发布。不会强制覆盖或更新未选仓库。"
        private const val KIT=KitDistributionPolicy.SOURCE
        private const val LOCK="mykit-components.lock.json"
    }
    private fun api(repo:String,path:String)=GitHubClient(context,repo).getJson(path,token,16_000_000)
    private fun sha(value:String):String=value.also{require(KitDistributionPolicy.validSha(it)){"无效 Git SHA"}}
    private fun head(repo:String)=sha(api(repo,"/git/ref/heads/"+KitDistributionPolicy.branch(repo.substringAfter('/'))).getJSONObject("object").getString("sha"))
    private fun tree(repo:String,treeSha:String):Map<String,JSONObject>{
        val j=api(repo,"/git/trees/"+sha(treeSha)+"?recursive=1")
        require(!j.optBoolean("truncated")){"文件树不完整"}
        return KitDistributionPolicy.list(j.getJSONArray("tree")).filter{it.getString("type")=="blob"}.associateBy{it.getString("path")}
    }
    private fun file(repo:String,path:String,rev:String):ByteArray{
        require(path.matches(Regex("[A-Za-z0-9_./-]+"))&&!path.startsWith("/")&&path.split('/').none{it==".."||it=="."||it.isEmpty()}){"无效路径"}
        val f=api(repo,"/contents/"+path+"?ref="+sha(rev))
        require(f.getString("type")=="file"&&f.getString("encoding")=="base64"&&!f.has("target")){"不支持的文件类型"}
        val bytes=Base64.decode(f.getString("content"),Base64.DEFAULT)
        require(KitCompare.blobSha(bytes)==sha(f.getString("sha"))){"内容校验失败"}
        return bytes
    }
    private fun utf8(bytes:ByteArray):String=String(bytes,Charsets.UTF_8).also{require(it.toByteArray(Charsets.UTF_8).contentEquals(bytes)){"不支持非 UTF-8 组件"}}
    private fun json(repo:String,path:String,rev:String)=JSONObject(utf8(file(repo,path,rev)))
    private fun write(repo:String,path:String,method:String,body:JSONObject):JSONObject{
        require(repo.startsWith("z2846852/")&&KitDistributionPolicy.eligible(repo.substringAfter('/')))
        require((method=="POST"&&path in setOf("/git/blobs","/git/trees","/git/commits"))||(method=="PATCH"&&path=="/git/refs/heads/"+KitDistributionPolicy.branch(repo.substringAfter('/'))))
        check(!Thread.currentThread().isInterrupted)
        val client=GitHubClient(context,repo)
        val c=(URL(client.repositoryUrl+path).openConnection() as HttpURLConnection).apply{
            requestMethod=method;instanceFollowRedirects=false;connectTimeout=15000;readTimeout=60000;doOutput=true
            setRequestProperty("User-Agent","MyPlan")
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val data=body.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            val status=c.responseCode
            GitHubRequestStats.record(context,"kit-distribution",status)
            if(status !in 200..299)throw GitHubClient.HttpError(status,c.getHeaderField("Retry-After"))
            return JSONObject(c.inputStream.bufferedReader(Charsets.UTF_8).use{it.readText()})
        }finally{c.disconnect()}
    }
    private fun blob(repo:String,path:String,mode:String,data:ByteArray):JSONObject{
        require(mode in setOf("100644","100755")){"不支持符号链接或非普通文件"}
        val expected=KitCompare.blobSha(data)
        val actual=sha(write(repo,"/git/blobs","POST",JSONObject().put("encoding","base64").put("content",Base64.encodeToString(data,Base64.NO_WRAP))).getString("sha"))
        require(actual==expected){"Git blob 校验失败"}
        return JSONObject().put("path",path).put("mode",mode).put("type","blob").put("sha",actual)
    }
    private fun bytes(j:JSONObject)=(j.toString(2)+"\n").toByteArray(Charsets.UTF_8)
    private fun sourceReady(rev:String){
        val meta=api(KIT,"")
        require(meta.getString("full_name").equals(KIT,true)&&meta.optBoolean("private")&&meta.getString("default_branch")=="main"){"My Kit 身份或可见性变化"}
        require(head(KIT)==rev){"My Kit 已变化，请先刷新依赖"}
    }
    private fun syncHost(name:String,host:JSONObject,allowed:JSONObject,rev:String,sourceTree:Map<String,JSONObject>,
                         groupsToSync:Set<String>?,allowReviewedUsage:Boolean,mayPublish:()->Boolean):String?{
        val repo="z2846852/"+name
        val meta=api(repo,"")
        val branch=KitDistributionPolicy.branch(name)
        require(meta.getString("full_name").equals(repo,true)&&!meta.optBoolean("archived")&&meta.getString("default_branch")==branch&&host.getString("branch")==branch&&allowed.optString("branch","main")==branch){"目标仓库已归档或身份/分支变化"}
        require(meta.optJSONObject("permissions")?.optBoolean("push",true)!=false){"PAT 无写权限"}
        val parent=head(repo)
        val baseTree=sha(api(repo,"/git/commits/"+parent).getJSONObject("tree").getString("sha"))
        val files=tree(repo,baseTree)
        fun mode(path:String)=files[path]?.getString("mode")?:error("目标缺失 "+path)
        val lock=if(LOCK in files)json(repo,LOCK,parent)else JSONObject().put("schema",1).put("source",KIT).put("files",JSONObject())
        require(lock.getInt("schema")==1&&lock.getString("source")==KIT){"无效组件锁"}
        val saved=lock.getJSONObject("files")
        val pending=linkedMapOf<String,Pair<String,ByteArray>>()
        val groups=host.getJSONObject("groups")
        val permitted=allowed.getJSONObject("groups")
        val seen=hashSetOf<String>()
        val sourceCache=mutableMapOf<String,ByteArray>()
        fun rendered(f:JSONObject):ByteArray{
            val p=f.getString("source")
            val raw=sourceCache.getOrPut(p){
                val data=file(KIT,p,rev)
                require(KitCompare.blobSha(data)==sourceTree[p]?.getString("sha")){"源快照不一致"}
                data
            }
            if(!f.has("profile"))return raw
            val profile=json(KIT,"compat/legacy-native/profiles.json",rev).getJSONObject(f.getString("profile"))
            return Regex("@([A-Z_0-9]+)@").replace(utf8(raw)){profile.getString(it.groupValues[1])}.toByteArray(Charsets.UTF_8)
        }
        for(group in groups.keys().asSequence().sorted()){
            val spec=groups.getJSONObject(group)
            if(spec.has("manual")||(groupsToSync!=null&&group !in groupsToSync))continue
            val rule=permitted.optJSONObject(group)?:continue
            KitDistributionPolicy.approveGroup(spec,rule)
            val usage=group==KitDistributionPolicy.USAGE
            if(usage){
                require(allowReviewedUsage&&name in KitDistributionPolicy.usageHosts&&groupsToSync?.contains(group)==true){"用量组件须由用户手动分发"}
                val proposed=KitDistributionPolicy.list(spec.getJSONArray("files")).associate{
                    it.getString("destination") to sha(sourceTree[it.getString("source")]?.getString("sha").orEmpty())
                }
                require(KitDistributionPolicy.reviewedUsage(rule,proposed)){"用量代码与已审核版本不同，需重新审核；未写入"}
            }
            val targets=linkedMapOf<String,String>()
            var changed=false
            for(f in KitDistributionPolicy.list(spec.getJSONArray("files"))){
                val path=f.getString("destination")
                val source=f.getString("source")
                require(seen.add(path)&&path!=LOCK){"重复或非法目标路径"}
                val data=rendered(f)
                val desired=KitCompare.blobSha(data)
                val actual=files[path]?.getString("sha")
                val prior=saved.optJSONObject(path)
                if(prior!=null)require(prior.getString("source")==source){"锁来源变化 "+path}
                val baseline=sha(prior?.getString("sha")?:f.getString("baseline"))
                val state=KitCompare.state(actual,desired,baseline)
                require(state!=KitState.CONFLICT){"宿主冲突/缺失： "+path+"；未写入"}
                targets[path]=desired
                if(state==KitState.OUTDATED){
                    pending[path]=mode(path) to data
                    changed=true
                }
                if(state==KitState.OUTDATED||prior==null)saved.put(path,JSONObject().put("sha",desired).put("source",source).put("commit",rev))
            }
            if(usage&&changed&&rule.has("componentLock")){
                val component=rule.getString("componentLock")
                require(component=="mykit-feature-usage.lock.json"&&seen.add(component)){"无效用量锁"}
                val legacy=json(repo,component,parent)
                require(legacy.getInt("schema")==1&&legacy.getString("component")==group&&legacy.getString("source")==KIT){"用量锁来源变化"}
                val rows=legacy.getJSONObject("files")
                require(rows.keys().asSequence().toSet()==targets.keys){"用量锁文件范围变化"}
                for((path,target) in targets){
                    val row=rows.getJSONObject(path)
                    val current=saved.getJSONObject(path)
                    require(row.getString("source")==current.getString("source")){"用量锁路径变化"}
                    if(row.getString("sha")!=target){
                        row.put("sha",target).put("commit",rev)
                    }
                }
                pending[component]=mode(component) to bytes(legacy)
            }
            val legacyPath=KitDistributionPolicy.lockPath(spec)
            if(changed&&legacyPath.isNotEmpty()){
                require(legacyPath in setOf("mykit-update.lock.json","mykit-calendar.lock.json")&&seen.add(legacyPath)){"非法历史锁"}
                val legacy=json(repo,legacyPath,parent)
                require(legacy.getString("source")==KIT){"历史锁来源变化"}
                legacy.put("commit",rev)
                if(legacy.has("files"))for(row in KitDistributionPolicy.list(legacy.getJSONArray("files"))){
                    targets[row.getString("destination")]?.let{row.put("sha",it)}
                }else if(legacy.has("sha")){
                    legacy.put("sha",targets[legacy.getString("destination")]?:error("历史锁目标不匹配"))
                }
                pending[legacyPath]=mode(legacyPath) to bytes(legacy)
            }
        }
        if(pending.isEmpty())return null
        pending[LOCK]=(files[LOCK]?.getString("mode")?:"100644") to bytes(lock)
        // Revalidate both refs before constructing the commit, and again before publishing it.
        require(head(KIT)==rev&&head(repo)==parent){"源或宿主已更新，请刷新"}
        val entries=JSONArray()
        for((path,pair) in pending)entries.put(blob(repo,path,pair.first,pair.second))
        val t=sha(write(repo,"/git/trees","POST",JSONObject().put("base_tree",baseTree).put("tree",entries)).getString("sha"))
        val c=sha(write(repo,"/git/commits","POST",JSONObject().put("message","chore(mykit): sync reviewed snapshots "+rev.take(12)).put("tree",t).put("parents",JSONArray().put(parent))).getString("sha"))
        require(head(KIT)==rev&&head(repo)==parent){"源或宿主已更新；未更新分支"}
        require(mayPublish()){"本次自动分发已停止"}
        val result=write(repo,"/git/refs/heads/"+branch,"PATCH",JSONObject().put("sha",c).put("force",false))
        require(result.getJSONObject("object").getString("sha")==c){"分支更新结果未知，请刷新核对"}
        return c
    }
    fun sync(repos:List<String>,expectedSha:String,progress:(String,String)->Unit):String =
        syncOwners(repos,expectedSha,null,{_,_->}, {true},progress)

    fun syncOwners(repos:List<String>,expectedSha:String,groupsToSync:Map<String,Set<String>>?,
                   receipt:(String,Result<String?>)->Unit,mayPublish:()->Boolean,progress:(String,String)->Unit,
                   allowReviewedUsage:Boolean=false):String{
        require(token.isNotBlank()){"请配置设备 PAT：My Kit Contents 读、目标 Contents 写"}
        require(repos.isNotEmpty()&&repos.distinct().size==repos.size&&repos.all{it.startsWith("z2846852/")&&KitDistributionPolicy.eligible(it.substringAfter('/'))}){"未登记或非法目标"}
        val rev=sha(expectedSha)
        progress("核对 My Kit 固定快照（编译与测试由宿主执行）",PAGE)
        sourceReady(rev)
        val registry=json(KIT,"dependencies/hosts.json",rev)
        require(registry.getInt("schema")==1&&registry.getString("source")==KIT)
        val hosts=registry.getJSONObject("hosts")
        val allow=JSONObject(context.assets.open("kit-distribution-allowlist.json").bufferedReader(Charsets.UTF_8).use{it.readText()})
        val sourceTree=tree(KIT,sha(api(KIT,"/git/commits/"+rev).getJSONObject("tree").getString("sha")))
        val notes=mutableListOf<String>()
        for(repo in repos){
            check(!Thread.currentThread().isInterrupted)
            val name=repo.substringAfter('/')
            val url="https://github.com/"+repo+"/actions"
            progress("正在核对/分发 "+name,url)
            val result=runCatching{
                val groupScope=groupsToSync?.get(repo)
                if(groupsToSync!=null&&groupScope.isNullOrEmpty())null
                else syncHost(name,hosts.getJSONObject(name),allow.getJSONObject(name),rev,sourceTree,groupScope,allowReviewedUsage,mayPublish)
            }
            receipt(repo,result)
            notes.add(name+"： "+result.fold(
                {commit->if(commit==null)"无需更新" else "源码已同步 "+commit.take(8)+"；构建/发布待查"},
                {"未确认同步 · "+(it.message?: "未知错误")}))
            progress(notes.joinToString("\n"),url)
        }
        return notes.joinToString("\n")
    }
}
