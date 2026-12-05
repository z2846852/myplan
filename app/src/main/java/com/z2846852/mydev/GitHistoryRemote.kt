package com.z2846852.mydev

import android.content.Context
import android.util.Base64
import com.z2846852.mykit.GitHubClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

internal class GitHistoryRemote(context:Context,private val repo:String,private val token:String){
    private val client=GitHubClient(context,repo)
    data class Commit(val sha:String,val message:String,val author:String,val date:String,val parents:List<String>)
    data class Changed(val name:String,val previous:String,val status:String,val additions:Int,val deletions:Int,val bytes:Long?=null)
    data class Detail(val sha:String,val parent:String?,val files:List<Changed>,val capped:Boolean)
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8").replace("+","%20")
    private fun sha(s:String)=s.also{require(it.matches(Regex("[0-9a-f]{40}"))){"无效 Git SHA"}}
    private fun objects(a:JSONArray)= (0 until a.length()).map{a.getJSONObject(it)}
    private fun parents(j:JSONObject)=objects(j.getJSONArray("parents")).map{sha(it.getString("sha"))}
    fun head():String{
        val info=client.repositoryInfo(token)
        if(repo.equals("z2846852/mydiary",true))check(token.isNotBlank()&&info.optBoolean("private")){"仅允许查看指定私有日记仓库"}
        val branch=info.getString("default_branch")
        return sha(client.getJson("/commits/"+enc(branch),token,16_000_000).getString("sha"))
    }
    fun history(head:String,page:Int):List<Commit>{
        val c=client.open(client.repositoryUrl+"/commits?sha="+sha(head)+"&per_page=30&page="+page,token)
        try{
            val data=c.inputStream.bufferedReader(Charsets.UTF_8).use{it.readText()}
            return objects(JSONArray(data)).map{j->
                val commit=j.getJSONObject("commit");val a=commit.optJSONObject("author")
                Commit(sha(j.getString("sha")),commit.optString("message"),a?.optString("name").orEmpty(),a?.optString("date").orEmpty(),parents(j))
            }
        }finally{c.disconnect()}
    }
    fun detail(id:String):Detail{
        val files=ArrayList<Changed>();var parent:String?=null
        for(page in 1..30){
            val j=client.getJson("/commits/"+sha(id)+"?per_page=100&page="+page,token,16_000_000)
            check(j.getString("sha")==id)
            if(page==1)parent=parents(j).firstOrNull()
            val list=objects(j.getJSONArray("files"))
            files.addAll(list.map{Changed(it.getString("filename"),it.optString("previous_filename"),it.getString("status"),it.optInt("additions"),it.optInt("deletions"))})
            if(list.size<100)return Detail(id,parent,files,false)
        }
        return Detail(id,parent,files,true)
    }
    private fun read(path:String,ref:String):String{
        val p=path.split('/')
        require(p.none{it.isBlank()||it=="."||it==".."})
        val j=client.getJson("/contents/"+p.joinToString("/"){enc(it)}+"?ref="+sha(ref),token,16_000_000)
        check(j.optString("type")=="file"&&!j.has("submodule_git_url")&&!j.has("target")){"不支持的文件类型"}
        val size=j.getLong("size")
        check(size in 0..4_194_304L){"文件超过 4 MiB，未截断显示"}
        val id=sha(j.getString("sha"))
        val blob=if(j.optString("encoding")=="base64")j else client.getJson("/git/blobs/"+id,token,16_000_000)
        check(blob.optString("encoding")=="base64"){"不支持的文件编码"}
        val bytes=Base64.decode(blob.getString("content"),Base64.DEFAULT)
        check(bytes.size.toLong()==size){"文件长度校验失败"}
        val digest=MessageDigest.getInstance("SHA-1")
        digest.update(("blob "+bytes.size+"\u0000").toByteArray(Charsets.UTF_8))
        check(digest.digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}==id){"文件 SHA 校验失败"}
        check(bytes.none{it==0.toByte()}){"二进制文件，不支持文本对比"}
        val text=try{Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()}
            catch(e:java.nio.charset.CharacterCodingException){error("不是 UTF-8 文本，未伪造差异")}
        check(!text.startsWith("version https://git-lfs.github.com/spec/v1\n")){"Git LFS 文件，不支持文本对比"}
        return text
    }
    fun compare(d:Detail,f:Changed):String{
        val old=when(f.status){
            "added"->""
            "renamed","copied"->read(f.previous.ifBlank{error("缺少旧文件路径")},d.parent?:error("缺少父提交"))
            else->read(f.name,d.parent?:error("缺少父提交"))
        }
        val new=if(f.status=="removed")"" else read(f.name,d.sha)
        return GitSideDiff.html(f.name,old,new)
    }
}
