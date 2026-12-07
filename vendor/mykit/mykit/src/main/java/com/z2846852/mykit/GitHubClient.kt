package com.z2846852.mykit

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking network client: call from an IO worker, not the main thread. */
class GitHubClient(context: Context, repository: String) {
    private val app = context.applicationContext
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        require(repository.split('/').none { it == "." || it == ".." })
    }
    val repositoryUrl = "https://api.github.com/repos/"+repository
    class HttpError(val status: Int, val retryAfter: String?, val rateRemaining:String?=null, val rateReset:String?=null) :
        IOException("GitHub HTTP "+status+when(status){401->"：PAT 无效";403->"：权限不足或限流";404->"：资源不存在或未授权";429->"：请求限流";else->""}+(retryAfter?.let { "; Retry-After="+it } ?: "")+(rateRemaining?.let{"; API 剩余="+it}?:"")+(rateReset?.let{"; 重置 Unix 时间="+it}?:""))
    fun open(address:String, token:String = "", binary:Boolean = false, from:Long = 0): HttpURLConnection {
        require(from >= 0)
        var url=URL(address)
        // Authorization is sent only to api.github.com, never to a release CDN.
        repeat(6) {
            val host=url.host.lowercase(java.util.Locale.ROOT)
            require(url.protocol=="https" && url.userInfo==null && (url.port==-1 || url.port==443))
            require(host=="api.github.com" || host=="github.com" || host.endsWith(".githubusercontent.com"))
            if(host=="api.github.com") {
                val path=url.toURI().normalize().path
                val base=URL(repositoryUrl).path
                require((path==base || path.startsWith(base+"/")) && path.split('/').none { it=="." || it==".." }) { "GitHub repository mismatch" }
            }
            val c=(url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects=false
                connectTimeout=15000;readTimeout=45000
                setRequestProperty("User-Agent","MyKit/0.1.0")
                setRequestProperty("Accept-Encoding","identity")
                if(from>0) setRequestProperty("Range","bytes="+from+"-")
                if(host=="api.github.com"){
                    if(token.isNotBlank()) setRequestProperty("Authorization","Bearer "+token)
                    setRequestProperty("Accept",if(binary)"application/octet-stream" else "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version","2022-11-28")
                }
            }
            val status=try { c.responseCode } catch(e:IOException) { c.disconnect(); GitHubRequestStats.record(app,"network",0); throw e }
            GitHubRequestStats.record(app,if(binary)"asset" else "api",status)
            if(status in 300..399){
                val next=c.getHeaderField("Location");c.disconnect()
                require(!next.isNullOrBlank());url=URL(url,next);return@repeat
            }
            if(status!=200 && !(binary && from>0 && status==206)){
                val retry=c.getHeaderField("Retry-After")
                val remaining=c.getHeaderField("X-RateLimit-Remaining")
                val reset=c.getHeaderField("X-RateLimit-Reset");c.disconnect()
                throw HttpError(status,retry,remaining,reset)
            }
            return c
        }
        error("GitHub redirect limit exceeded")
    }
    private fun getText(relativePath:String, token:String="", maxBytes:Int=2_000_000): String {
        require(relativePath.isEmpty() || (relativePath.startsWith("/") && !relativePath.startsWith("//")))
        require(maxBytes in 1..16_000_000)
        val c=open(repositoryUrl+relativePath,token)
        try {
            val out=ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer=ByteArray(8192)
                while(true){
                    val n=input.read(buffer); if(n<0)break
                    require(out.size()+n<=maxBytes){"GitHub response too large"}
                    out.write(buffer,0,n)
                }
            }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }
    fun getJson(relativePath:String, token:String="", maxBytes:Int=2_000_000): JSONObject =
        JSONObject(getText(relativePath,token,maxBytes))
    /** Pin a branch or commit when opening history; load older pages explicitly. */
    fun recentCommits(ref:String, token:String="", page:Int=1): JSONArray {
        require(ref.isNotBlank() && page>0)
        val encoded=java.net.URLEncoder.encode(ref,"UTF-8").replace("+","%20")
        return JSONArray(getText("/commits?sha="+encoded+"&per_page=10&page="+page,token,16_000_000))
    }
    data class BlobSizes(val bytesByPath:Map<String,Long>,val truncated:Boolean)
    /** Metadata only. Missing paths in truncated trees remain unknown. */
    fun treeBlobSizes(treeSha:String,token:String=""):BlobSizes {
        require(treeSha.matches(Regex("[0-9a-f]{40}")))
        val j=getJson("/git/trees/"+treeSha+"?recursive=1",token,16_000_000)
        val a=j.getJSONArray("tree")
        val sizes=linkedMapOf<String,Long>()
        for(i in 0 until a.length()){
            val e=a.getJSONObject(i)
            val size=e.optLong("size",-1)
            if(e.optString("type")=="blob"&&size>=0)sizes[e.getString("path")]=size
        }
        return BlobSizes(sizes,j.optBoolean("truncated"))
    }
    fun latestRelease(token:String="")=getJson("/releases/latest",token)
    fun workflowRuns(token:String="", page:Int=1): JSONObject {
        require(page>0)
        return getJson("/actions/runs?per_page=30&page="+page,token)
    }
    fun repositoryInfo(token:String="")=getJson("",token)
}
