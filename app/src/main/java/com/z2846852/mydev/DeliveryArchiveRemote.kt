package com.z2846852.mydev

import android.content.Context
import android.util.AtomicFile
import com.z2846852.mykit.GitHubClient
import com.z2846852.mykit.GitHubRequestStats
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import java.security.MessageDigest

internal data class ArchiveSource(val rows:List<ArchiveEntry>,val note:String="",val head:String="")
internal class DeliveryArchiveRemote(private val context:Context,private val token:String){
    private val source=Source(context,token)
    fun projects(owner:String,excluded:Set<String>)=source.repos(owner).filter{DeliveryArchive.forAccount(it,owner,excluded)}

    private fun read(c:HttpURLConnection):String{
        val o=ByteArrayOutputStream()
        c.inputStream.use{ input ->
            val b=ByteArray(8192)
            while(true){val n=input.read(b);if(n<0)break;check(o.size()+n<=16_000_000){"GitHub 响应过大"};o.write(b,0,n)}
        }
        return o.toString("UTF-8")
    }
    private fun get(repo:String,path:String):JSONArray{
        val client=GitHubClient(context,repo)
        val c=client.open(client.repositoryUrl+path,token)
        return try{JSONArray(read(c))}finally{c.disconnect()}
    }

    private fun collect(repo:String,url:(Int)->String,onRow:(JSONObject)->Unit):Boolean{
        for(page in 1..100){
            val a=get(repo,url(page))
            DeliveryArchive.rows(a).forEach(onRow)
            if(a.length()<100)return true
        }
        return false
    }

    fun issues(repo:String):ArchiveSource{
        val result=ArrayList<ArchiveEntry>()
        val done=try{collect(repo,{"/issues?state=all&sort=created&direction=asc&per_page=100&page=$it"}){
            DeliveryArchive.issue(repo,it)?.let(result::add)
        }}catch(e:GitHubClient.HttpError){
            if(e.status==410)return ArchiveSource(emptyList(),"Issue 已禁用") else throw e
        }
        return ArchiveSource(result.distinctBy{it.key},if(done)"" else "Issue 超过 10,000 条，未读全")
    }

    fun commits(repo:String,issues:List<ArchiveEntry>,old:ArchiveSource?):ArchiveSource{
        val client=GitHubClient(context,repo)
        val branch=source.repoMeta(repo).branch
        val ref=java.net.URLEncoder.encode(branch,"UTF-8")
        val head=try{client.getJson("/commits/$ref",token,16_000_000).getString("sha")}
            catch(e:GitHubClient.HttpError){if(e.status==409)return ArchiveSource(emptyList(),"空仓库") else throw e}
        require(head.matches(Regex("[0-9a-f]{40}")))
        // Re-evaluate PR relationships even when commits do not change in the UI.
        val prs=issues.filter{it.key.contains(":pull:")}.mapNotNull{it.key.substringAfterLast(':').toIntOrNull()}.toSet()
        val result=ArrayList<ArchiveEntry>()
        for(page in 1..100){
            val a=get(repo,"/commits?sha=$head&per_page=100&page=$page")
            for(j in DeliveryArchive.rows(a)){
                val sha=j.getString("sha")
                if(old!=null&&sha==old.head&&old.note.isBlank())return ArchiveSource((result+old.rows).distinctBy{it.key},head=head)
                val commit=j.getJSONObject("commit")
                val date=commit.optJSONObject("committer")?.optString("date").orEmpty()
                DeliveryArchive.commit(repo,sha,commit.optString("message"),date,j.getJSONArray("parents").length(),prs)?.let(result::add)
            }
            if(a.length()<100)return ArchiveSource(result.distinctBy{it.key},head=head)
        }
        return ArchiveSource(result.distinctBy{it.key},"Git 提交超过 10,000 条，未读全",head)
    }

    fun formal(repo:String):ArchiveSource{
        val doc=try{source.requirementDocument(repo)}
            catch(e:GitHubClient.HttpError){
                if(e.status==404)return ArchiveSource(emptyList()) else throw e
            }
        return ArchiveSource(RequirementEditor.rows(doc.text).map{DeliveryArchive.formal(repo,it)})
    }

    fun legacyRequirements(repo:String):ArchiveSource{
        // Window has an authoritative JSON status table; older handoff documents are links only.
        val client=GitHubClient(context,repo)
        val branch=java.net.URLEncoder.encode(source.repoMeta(repo).branch,"UTF-8")
        val j=client.getJson("/contents/docs/requirements.json?ref="+branch,token,4_000_000)
        require(j.optString("type")=="file"&&j.optString("encoding")=="base64")
        val raw=String(android.util.Base64.decode(j.getString("content"),android.util.Base64.DEFAULT),Charsets.UTF_8)
        val rows=DeliveryArchive.rows(JSONObject(raw).getJSONArray("requirements")).map{DeliveryArchive.windowFormal(repo,it)}
        val documents=listOf("TODO.md" to "Window 早期待办清单","todo.txt" to "Window 后续交接待办",
            "%E9%9C%80%E6%B1%82.txt" to "Window 原始需求说明").map{DeliveryArchive.sourceDocument(repo,it.first,it.second)}
        return ArchiveSource(rows+documents)
    }

    fun feedback(repo:String,excluded:Set<String>,central:Boolean):ArchiveSource{
        val doc=source.feedbackDocument(repo)
        return ArchiveSource(FeedbackInbox.rows(doc.text).mapNotNull{
            val target=if(!central)repo else if(it.optBoolean("unassigned"))"unassigned" else it.optString("target_repo").ifBlank{repo}
            if(target=="unassigned"||DeliveryArchive.forAccount(target,repo.substringBefore('/'),excluded))
                DeliveryArchive.feedback(target,it,!central)
            else null
        })
    }

    fun calendar(owner:String):List<CalendarDay>{
        require(token.isNotBlank()){"需要 GitHub PAT 才能读取官方贡献日历"}
        require(owner.matches(Regex("[A-Za-z0-9-]{1,39}")))
        val today=LocalDate.now(ZoneOffset.UTC)
        val query="query(\$login:String!,\$from:DateTime!,\$to:DateTime!){user(login:\$login){contributionsCollection(from:\$from,to:\$to){contributionCalendar{weeks{contributionDays{date contributionCount contributionLevel}}}}}}"
        val payload=JSONObject().put("query",query).put("variables",JSONObject().put("login",owner)
            .put("from",today.minusDays(364).toString()+"T00:00:00Z").put("to",java.time.Instant.now().toString()))
            .toString().toByteArray(Charsets.UTF_8)
        val c=(URL("https://api.github.com/graphql").openConnection() as HttpURLConnection).apply{
            instanceFollowRedirects=false;requestMethod="POST";connectTimeout=15000;readTimeout=30000;doOutput=true
            setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("User-Agent","MyDev");setRequestProperty("Content-Type","application/json")
        }
        return try{
            c.setFixedLengthStreamingMode(payload.size); c.outputStream.use{it.write(payload)}
            val code=c.responseCode;GitHubRequestStats.record(context,"activity-calendar",code)
            check(code==200){"GitHub 日历读取失败（HTTP $code）"}
            DeliveryArchive.calendar(JSONObject(read(c)))
        }finally{c.disconnect()}
    }
}

internal class DeliveryArchiveCache(context:Context,identity:String){
    private fun hash(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private val dir=File(context.noBackupFilesDir,"delivery-history-v1/"+hash(identity)).apply{mkdirs()}
    private fun file(key:String)=AtomicFile(File(dir,hash(key)+".json"))
    fun read(key:String):JSONObject?=runCatching{JSONObject(file(key).readFully().toString(Charsets.UTF_8))}.getOrNull()
    fun put(key:String,j:JSONObject){
        val f=file(key)
        val out=f.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
    }
    fun source(key:String):ArchiveSource?=read(key)?.let{
        runCatching{ArchiveSource(DeliveryArchive.rows(it.getJSONArray("rows")).map(ArchiveEntry::read),it.optString("note"),it.optString("head"))}.getOrNull()
    }
    fun put(key:String,source:ArchiveSource){
        put(key,JSONObject().put("rows",JSONArray(source.rows.map(ArchiveEntry::json))).put("note",source.note).put("head",source.head))
    }
}
