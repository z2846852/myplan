package com.z2846852.mydev

import android.content.Context
import com.z2846852.mykit.RequirementTables
import com.z2846852.mykit.RequirementPreview
import com.z2846852.mykit.GitHubClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import java.io.IOException
import com.z2846852.mykit.GitHubRequestStats

class Source(private val context:Context,private val token:String) {
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun read(c:HttpURLConnection):String {
        try {
            val out=ByteArrayOutputStream()
            c.inputStream.use { input ->
                val b=ByteArray(8192)
                while(true){val n=input.read(b);if(n<0)break;require(out.size()+n<=8_000_000){"响应过大"};out.write(b,0,n)}
            }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }
    private fun client(repo:String)=GitHubClient(context,repo)
    internal fun repoMeta(repo:String):RepoMeta {
        val info=client(repo).repositoryInfo(token)
        return RepoMeta(repo,info.optString("pushed_at",""),info.optString("default_branch",""))
    }
    fun checkTarget(repo:String):String {
        val info=client(repo).repositoryInfo(token)
        val branch=info.optString("default_branch")
        require(branch.isNotBlank()){"目标仓库未初始化，需先有默认分支"}
        val permissions=info.optJSONObject("permissions")
        // Repository-level push may be true even when the PAT itself is read-only.
        if(permissions?.has("push")==true && !permissions.optBoolean("push"))throw SyncHttpError(403,"仓库返回 push=false；请检查仓库授权及 Contents: Read and write",null,false)
        return branch
    }
    internal fun requirementDocument(repo:String,knownBranch:String?=null):RequirementDocument{
        require(ArchivePath.validRepo(repo))
        if(repo.equals(FeedbackInbox.ACTIVE_REPO,true)){
            require(token.isNotBlank()){"请配置可读取私有 mydiary 的 PAT"}
            val diaryBranch=FeedbackInbox.privateDiaryBranch(client(FeedbackInbox.DIARY_REPO).repositoryInfo(token))
            val moved=readFeedbackFile(FeedbackInbox.DIARY_REPO,FeedbackInbox.DIARY_PATH,diaryBranch)
            FeedbackInbox.document(moved.text)
            return moved.copy(branch="main",diaryBranch=diaryBranch)
        }
        val branch=knownBranch?.takeIf{it.isNotBlank()}?:repoMeta(repo).branch
        require(branch.isNotBlank()){"仓库没有默认分支"}
        val f=client(repo).getJson("/contents/docs/REQUIREMENTS.md?ref="+enc(branch),token,4_000_000)
        require(f.optString("encoding")=="base64"&&f.optString("type")=="file"){"需求文件格式不支持"}
        val sha=f.getString("sha");require(sha.matches(Regex("[0-9a-f]{40}")))
        val md=String(android.util.Base64.decode(f.getString("content"),android.util.Base64.DEFAULT),Charsets.UTF_8)
        RequirementEditor.rows(md)
        return RequirementDocument(branch,sha,md)
    }
    internal fun uploadRequirementDocument(repo:String,draft:RequirementDraft):String{
        require(ArchivePath.validRepo(repo)&&token.isNotBlank()){"请配置 Contents: Read and write PAT"}
        require(draft.edited!=draft.original&&draft.sha.matches(Regex("[0-9a-f]{40}")))
        val originalRows=RequirementEditor.rows(draft.original)
        val nextRows=RequirementEditor.rows(draft.edited)
        require(originalRows.isNotEmpty()&&nextRows.isNotEmpty()){"不能清空正式需求表"}
        val branch=checkTarget(repo)
        require(branch==draft.branch){"默认分支已变化，请刷新核对"}
        val remote=requirementDocument(repo)
        if(remote.text==draft.edited)return remote.sha
        require(remote.branch==draft.branch&&remote.sha==draft.sha&&remote.text==draft.original){"远端需求已变化，保留草稿，请先刷新核对"}
        val encoded=android.util.Base64.encodeToString(draft.edited.toByteArray(Charsets.UTF_8),android.util.Base64.NO_WRAP)
        val payload=JSONObject().put("message","docs: update acceptance requirements from MyDev")
            .put("branch",draft.branch).put("sha",draft.sha).put("content",encoded)
        val c=(URL("https://api.github.com/repos/$repo/contents/docs/REQUIREMENTS.md").openConnection() as HttpURLConnection).apply{
            requestMethod="PUT";instanceFollowRedirects=false;connectTimeout=15000;readTimeout=60000;doOutput=true
            setRequestProperty("User-Agent","MyDev");setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28");setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val bytes=payload.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(bytes.size);c.outputStream.use{it.write(bytes)}
            val status=c.responseCode;GitHubRequestStats.record(context,"requirements-write",status)
            require(status==200){"上传 HTTP "+status+"；草稿保留，请刷新核对"}
            return JSONObject(read(c)).getJSONObject("commit").getString("sha")
        }finally{c.disconnect()}
    }
    private fun readFeedbackFile(repo:String,path:String,branch:String):RequirementDocument{
        val f=client(repo).getJson("/contents/"+path+"?ref="+enc(branch),token,4_000_000)
        require(f.optString("encoding")=="base64"&&f.optString("type")=="file"&&
            !f.has("target")&&!f.has("submodule_git_url")){"反馈文件格式不支持"}
        val sha=f.getString("sha");require(sha.matches(Regex("[0-9a-f]{40}")))
        val text=String(android.util.Base64.decode(f.getString("content"),android.util.Base64.DEFAULT),Charsets.UTF_8)
        return RequirementDocument(branch,sha,text)
    }
    internal fun feedbackDocument(repo:String,knownBranch:String?=null):RequirementDocument{
        require(ArchivePath.validRepo(repo))
        val branch=knownBranch?.takeIf{it.isNotBlank()}?:repoMeta(repo).branch
        require(branch.isNotBlank()){"仓库没有默认分支"}
        val old=try{readFeedbackFile(repo,FeedbackInbox.PATH,branch)}
        catch(e:GitHubClient.HttpError){
            if(e.status==404&&!repo.equals(FeedbackInbox.LEGACY_REPO,true))return RequirementDocument(branch,"",FeedbackInbox.empty)
            throw e
        }
        if(repo.equals(FeedbackInbox.LEGACY_REPO,true)&&FeedbackInbox.hasDiaryPointer(old.text)){
            require(token.isNotBlank()){"请配置可读取私有 mydiary 的 PAT"}
            val diaryBranch=FeedbackInbox.privateDiaryBranch(client(FeedbackInbox.DIARY_REPO).repositoryInfo(token))
            val moved=readFeedbackFile(FeedbackInbox.DIARY_REPO,FeedbackInbox.DIARY_PATH,diaryBranch)
            FeedbackInbox.document(moved.text)
            // Keep My Dev's logical branch for existing offline drafts; route physical CAS separately.
            return moved.copy(branch=branch,diaryBranch=diaryBranch)
        }
        FeedbackInbox.document(old.text)
        return old
    }
    internal fun syncFeedback(repo:String,draft:RequirementDraft,knownRemote:RequirementDocument?=null):RequirementDocument{
        require(ArchivePath.validRepo(repo)&&token.isNotBlank()){"请配置 Contents: Read and write PAT"}
        require(!repo.equals(FeedbackInbox.LEGACY_REPO,true)){"旧仓库已退役，请更新应用"}
        val branch=if(repo.equals(FeedbackInbox.ACTIVE_REPO,true))"main" else checkTarget(repo)
        val remote=knownRemote?:feedbackDocument(repo,branch)
        require(branch==remote.branch&&(draft.branch.isBlank()||draft.branch==branch)){"默认分支已变化"}
        val physicalBranch=remote.diaryBranch?.also{
            require(repo.equals(FeedbackInbox.ACTIVE_REPO,true))
            val checked=FeedbackInbox.privateDiaryBranch(client(FeedbackInbox.DIARY_REPO).repositoryInfo(token))
            require(checked==it&&remote.sha.isNotBlank()){"mydiary 目标变化，请刷新"}
        }?:branch
        require(!repo.equals(FeedbackInbox.ACTIVE_REPO,true)||remote.diaryBranch!=null){"中央反馈必须写入私有 My Diary"}
        val physicalRepo=if(remote.diaryBranch!=null)FeedbackInbox.DIARY_REPO else repo
        val physicalPath=if(remote.diaryBranch!=null)FeedbackInbox.DIARY_PATH else FeedbackInbox.PATH
        val merged=FeedbackInbox.merge(draft.original,draft.edited,remote.text)
        if(FeedbackInbox.diff(remote.text,merged).isEmpty())return remote
        val payload=JSONObject().put("message","data: sync feedback inbox").put("branch",physicalBranch)
            .put("content",android.util.Base64.encodeToString(merged.toByteArray(Charsets.UTF_8),android.util.Base64.NO_WRAP))
        if(remote.sha.isNotEmpty())payload.put("sha",remote.sha)
        val c=(URL("https://api.github.com/repos/$physicalRepo/contents/"+physicalPath).openConnection() as HttpURLConnection).apply{
            requestMethod="PUT";instanceFollowRedirects=false;connectTimeout=15000;readTimeout=60000;doOutput=true
            setRequestProperty("User-Agent","MyDev");setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28");setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val bytes=payload.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(bytes.size);c.outputStream.use{it.write(bytes)}
            val status=c.responseCode;GitHubRequestStats.record(context,"feedback-write",status)
            require(status==200||status==201){"同步 HTTP "+status+"；草稿保留"}
            val result=JSONObject(read(c))
            val sha=result.getJSONObject("content").getString("sha")
            return remote.copy(sha=sha,text=merged)
        }finally{c.disconnect()}
    }
    internal fun historicalIssues(repo:String):List<HistoryEvidence>{
        require(ArchivePath.validRepo(repo))
        val a=array(repo,"/issues?state=all&order=desc&sort=updated&per_page=30")
        return rows(a).filterNot{it.has("pull_request")}.map{j->
            HistoryEvidence.issue(repo,j.getInt("number"),j.optString("title"),
                j.optString("closed_at").takeIf{it.isNotBlank()&&it!="null"}?:j.optString("updated_at"),
                j.optString("state"),j.optString("state_reason"))
        }.distinctBy{it.id}
    }
    internal fun requirementQueue(repo:String):List<QueueTicket>{
        val result=mutableListOf<QueueTicket>()
        for(page in 1..100){
            val a=array(repo,"/issues?state=all&per_page=100&page=$page")
            result+=rows(a).filterNot{it.has("pull_request")}.map{j->
                QueueTicket(j.getInt("number"),j.optString("title"),j.optString("html_url"),
                    j.optJSONArray("labels")?.let{labels->rows(labels).map{it.optString("name")}.toSet()}.orEmpty(),
                    j.optString("state"),j.optString("state_reason"))
            }.filter{it.isRequirement}
            if(a.length()<100)return result.distinctBy{it.number}
        }
        error("需求票超过分页上限；未返回不完整统计")
    }
    private fun issuePost(repo:String,path:String,payload:JSONObject):JSONObject{
        require(ArchivePath.validRepo(repo)&&path in listOf("/labels","/issues"))
        require(token.isNotBlank()){"请配置具有 Issues: Read and write 权限的 PAT"}
        val c=(URL("https://api.github.com/repos/$repo$path").openConnection() as HttpURLConnection).apply{
            requestMethod="POST";instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000;doOutput=true
            setRequestProperty("User-Agent","MyDev")
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val data=payload.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            val status=c.responseCode
            GitHubRequestStats.record(context,"issue-write",status)
            if(status!=201)throw GitHubClient.HttpError(status,c.getHeaderField("Retry-After"))
            return JSONObject(read(c))
        }finally{c.disconnect()}
    }
    internal fun createRequirement(repo:String,raw:String):Int{
        val value=raw.trim()
        require(value.isNotEmpty()&&value.length<=60000){"需求不能为空或超过 60000 字符"}
        val c=client(repo)
        try{c.getJson("/labels/"+enc("soul:new"),token)}
        catch(e:GitHubClient.HttpError){
            if(e.status!=404)throw e
            try{issuePost(repo,"/labels",JSONObject().put("name","soul:new").put("color","BFDADC").put("description","原始需求，等待 AI 拆解"))}
            catch(create:GitHubClient.HttpError){
                if(create.status!=422)throw create
                c.getJson("/labels/"+enc("soul:new"),token)
            }
        }
        val title="[NEW] "+value.lineSequence().first().trim().take(180)
        val issue=issuePost(repo,"/issues",JSONObject().put("title",title)
            .put("body",value).put("labels",JSONArray().put("soul:new")))
        return issue.getInt("number")
    }
    private fun array(repo:String,path:String):JSONArray {
        val c=client(repo)
        return JSONArray(read(c.open(c.repositoryUrl+path,token)))
    }
    private fun rows(a:JSONArray)= (0 until a.length()).map { a.getJSONObject(it) }
    val repoPushedAt=mutableMapOf<String,String>()
    val repoBranches=mutableMapOf<String,String>()
    fun repos(owner:String):List<String> {
        require(owner.matches(Regex("[A-Za-z0-9-]{1,39}"))){"GitHub 用户名无效"}
        val result=mutableListOf<String>()
        for(page in 1..100){
            val address=if(token.isBlank()) "https://api.github.com/users/$owner/repos?per_page=100&page=$page" else "https://api.github.com/user/repos?affiliation=owner,collaborator,organization_member&per_page=100&page=$page"
            val c=(URL(address).openConnection() as HttpURLConnection).apply{
                instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000
                setRequestProperty("Accept","application/vnd.github+json")
                setRequestProperty("User-Agent","MyDev")
                if(token.isNotBlank())setRequestProperty("Authorization","Bearer "+token)
            }
            val status=c.responseCode
            if(status!=200){c.disconnect();error("仓库列表 HTTP $status")}
            val a=JSONArray(read(c))
            val matching=rows(a).filter{it.optJSONObject("owner")?.optString("login").equals(owner,true)&&!it.optBoolean("archived")}

            matching.forEach{val name=it.getString("full_name");repoPushedAt[name]=it.optString("pushed_at","");repoBranches[name]=it.optString("default_branch","")}
            result+=matching.map{it.getString("full_name")}
            if(a.length()<100)return result.distinct().sorted()
        }
        error("仓库列表超出分页上限")
    }
    fun workflows(repo:String):List<Pair<String,String>> {
        val c=client(repo);val result=mutableListOf<Pair<String,String>>()
        for(page in 1..100){
            val endpoint="/actions/workflows?per_page=100&page=$page"
            val response=c.getJson(endpoint,token)
            val a=response.getJSONArray("workflows")
            result+=rows(a).map{it.getString("id") to it.optString("name")+" ("+it.optString("path")+")"}
            if(a.length()<100)return result
        }
        error("workflow 列表超出分页上限")
    }
    fun run(repo:String,id:String,sha:String?=null,branch:String?=null):Run?{
        require(id.matches(Regex("[0-9]+")))
        val c=client(repo);val path="/actions/workflows/$id/runs?per_page=1"+(sha?.let{"&head_sha="+enc(it)}?:"")+(branch?.takeIf{it.isNotBlank()}?.let{"&branch="+enc(it)}?:"")
        val response=c.getJson(path,token)
        val a=response.getJSONArray("workflow_runs")
        if(a.length()==0)return null
        val r=a.getJSONObject(0)
        return Run(r.optString("head_sha"),r.optString("status"),r.optString("conclusion"),r.optString("html_url"))
    }

    /** Latest published stable release (GitHub's latest endpoint); no historical totals. */
    fun latestRelease(repo:String):LatestRelease? {
        val endpoint="/releases/latest"
        val response=try { client(repo).getJson(endpoint,token) }
        catch(e:GitHubClient.HttpError){if(e.status==404)return null else throw e}

        val assets=response.optJSONArray("assets")?.let{rows(it)} ?: emptyList()
        val counts=assets.map{it.optString("name") to it.optLong("download_count",-1L)}
        val (full,delta)=DashboardStatus.counts(counts)
        val (fullMax,deltaMax)=DashboardStatus.maximums(counts)
        val release=LatestRelease(response.optString("tag_name").ifBlank{"未知"},full,delta,response.optString("html_url"),fullMax,deltaMax)
        return release
    }
    /** Read the repository's canonical registry; do not infer requirements from README prose. */
    fun requirementPreview(repo:String, branch:String, build:Run?, test:Run?):RequirementPreview? {
        val c=client(repo)
        val file=try{c.getJson("/contents/docs/REQUIREMENTS.md"+branch.takeIf{it.isNotBlank()}?.let{"?ref="+enc(it)}.orEmpty(),token,4_000_000)}
            catch(e:GitHubClient.HttpError){if(e.status==404)return null else throw e}
        require(file.optString("encoding")=="base64"){"需求文件编码不支持"}
        val md=String(android.util.Base64.decode(file.getString("content"),android.util.Base64.DEFAULT),Charsets.UTF_8)
        val registry=RequirementTables.registry(md)
        if(registry.isEmpty())return RequirementPreview(emptyList(),note="需求文件没有标准表格")
        val runId=test?.url?.let{Regex("""https://github\.com/"""+Regex.escape(repo)+"""/actions/runs/([0-9]+)(?:/.*)?""").matchEntire(it)?.groupValues?.get(1)}
        if(runId==null)return RequirementTables.combine(registry,null,null,"无独立测试记录")
        val report=runCatching{
            val artifacts=c.getJson("/actions/runs/$runId/artifacts?name=acceptance-report&per_page=100",token)
            val matches=rows(artifacts.getJSONArray("artifacts")).filter{it.optString("name")=="acceptance-report"&&!it.optBoolean("expired")}
            if(matches.size!=1)error("无有效验收报告")
            val id=matches.single().getLong("id")
            RequirementTables.report(acceptanceArtifact(repo,id))
        }
        return RequirementTables.combine(registry,report.getOrNull(),build?.sha?:test?.sha,
            report.exceptionOrNull()?.let{"报告不可用："+(it.message?:it.javaClass.simpleName).take(160)}.orEmpty())
    }
    /** GitHub signed artifact redirect: credentials only to the exact API URL. Bounded ZIP expansion. */
    private fun acceptanceArtifact(repo:String,id:Long):String{
        require(id>0&&ArchivePath.validRepo(repo))
        var url=URL("https://api.github.com/repos/$repo/actions/artifacts/$id/zip")
        repeat(5){hop->
            val host=url.host.lowercase(java.util.Locale.ROOT)
            require(url.protocol=="https"&&url.userInfo==null&&(url.port==-1||url.port==443))
            require(if(hop==0)host=="api.github.com" else host.endsWith(".githubusercontent.com")||host.endsWith(".blob.core.windows.net"))
            val c=(url.openConnection() as HttpURLConnection).apply{
                instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000
                setRequestProperty("User-Agent","MyDev");setRequestProperty("Accept","application/vnd.github+json")
                if(hop==0&&token.isNotBlank())setRequestProperty("Authorization","Bearer "+token)
            }
            try{
                val status=c.responseCode
                if(status in 300..399){url=URL(url,c.getHeaderField("Location")?:error("缺少报告地址"));return@repeat}
                require(status==200){"验收报告 HTTP $status"}
                val zipBytes=ByteArrayOutputStream()
                c.inputStream.use{input->val buf=ByteArray(8192);while(true){val n=input.read(buf);if(n<0)break;require(zipBytes.size()+n<=4_000_000){"验收报告压缩包过大"};zipBytes.write(buf,0,n)}}
                java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(zipBytes.toByteArray())).use{zip->
                    var total=0;var answer:String?=null;var entries=0
                    while(true){
                        val entry=zip.nextEntry?:break
                        require(++entries<=100){"报告文件过多"}
                        val out=ByteArrayOutputStream();val buf=ByteArray(8192)
                        while(true){val n=zip.read(buf);if(n<0)break;total+=n;require(total<=4_000_000){"验收报告解压过大"};if(entry.name=="acceptance-report.md")out.write(buf,0,n)}
                        if(entry.name=="acceptance-report.md"&&!entry.isDirectory){require(answer==null){"重复报告"};answer=out.toString("UTF-8")}
                        zip.closeEntry()
                    }
                    return answer?:error("缺少 acceptance-report.md")
                }
            }finally{c.disconnect()}
        }
        error("验收报告重定向过多")
    }
    fun releaseStats(repo:String):String {
        var apk=0L;var delta=0L;var other=0L;var latest=""
        for(page in 1..100){
            val endpoint="/releases?per_page=30&page=$page"
            val a=array(repo,endpoint)
            for(r in rows(a)){
                if(r.optBoolean("draft"))continue
                if(latest.isBlank()&&!r.optBoolean("prerelease"))latest=r.optString("tag_name")
                val assets=r.optJSONArray("assets")?:continue
                for(asset in rows(assets)){
                    val count=asset.optLong("download_count")
                    when(Status.asset(asset.optString("name"))){"APK"->apk+=count;"差分"->delta+=count;else->other+=count}
                }
            }
            if(a.length()<30)return "最近列出的正式版本：${latest.ifBlank{"无"}}\n现存附件下载：APK $apk · 差分 $delta · 其他 $other"
        }
        error("Release 数量超过分页上限，无法给出完整统计")
    }
    fun diary(repo:String,page:Int):List<JSONObject> {
        val endpoint="/commits?per_page=30&page=$page"
        val data=array(repo,endpoint)
        return rows(data)
    }
}
