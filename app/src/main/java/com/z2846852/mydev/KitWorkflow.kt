package com.z2846852.mydev

import android.content.Context
import com.z2846852.mykit.GitHubClient
import com.z2846852.mykit.GitHubRequestStats
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Dispatch the central workflow; never overwrite host files from the phone. */
internal class KitWorkflow(private val context:Context,private val token:String){
    companion object {
        const val PAGE="https://github.com/z2846852/mykit/actions/workflows/snapshot-sync.yml"
        private const val REPO="z2846852/mykit"
        private const val PATH="/actions/workflows/snapshot-sync.yml"
        const val confirmation="这不是各仓库的版本更新。My Kit 会把公共组件写入登记为自动同步且无冲突的仓库；范围不受本机隐藏设置影响。各仓库仍由自己的工作流构建和发布。未配置 My Kit 的跨仓库写入凭据时，分发不会执行。"
        fun uniqueNewRun(before:Set<Long>,after:List<Long>):Long?=
            after.distinct().filterNot{it in before}.singleOrNull()
        fun resultMessage(conclusion:String):String=when(conclusion){
            "success"->"分发工作流成功；仍可能有冲突或人工审核项"
            "failure"->"组件分发失败；查看 GitHub 的失败步骤，不要直接重试"
            "cancelled"->"分发已取消；请检查各仓库组件状态"
            else->"分发工作流结束："+conclusion
        }
    }
    private val client=GitHubClient(context,REPO)
    private fun runs():List<Long>{
        val a=client.getJson(PATH+"/runs?event=workflow_dispatch&branch=main&per_page=30",token).getJSONArray("workflow_runs")
        return (0 until a.length()).map{a.getJSONObject(it).getLong("id")}
    }
    private fun dispatch():Long?{
        require(token.isNotBlank()){"请配置 MyKit Actions 写权限的 PAT"}
        val c=(URL(client.repositoryUrl+PATH+"/dispatches").openConnection() as HttpURLConnection).apply{
            requestMethod="POST";instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000;doOutput=true
            setRequestProperty("User-Agent","MyDev")
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            setRequestProperty("Authorization","Bearer "+token)
            setRequestProperty("Content-Type","application/json; charset=utf-8")
        }
        try{
            val data=JSONObject().put("ref","main").toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            val status=c.responseCode
            GitHubRequestStats.record(context,"kit-dispatch",status)
            if(status==204)return null
            if(status in 200..299){
                return runCatching{JSONObject(c.inputStream.bufferedReader().use{it.readText()}).optLong("workflow_run_id",0)}.getOrNull()?.takeIf{it>0}
            }
            throw GitHubClient.HttpError(status,c.getHeaderField("Retry-After"))
        }finally{c.disconnect()}
    }
    fun sync(progress:(String,String)->Unit):String{
        require(token.isNotBlank()){"请配置 MyKit Actions 写权限的 PAT"}
        val before=runs().toSet()
        var runId=dispatch()
        progress("同步请求已受理，等待工作流出现",PAGE)
        // GitHub's 204 dispatch API does not return a run ID. Do not guess when several new manual runs appear.
        for(attempt in 0 until 60){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            if(runId==null){
                val after=runs()
                val fresh=after.distinct().filterNot{it in before}
                if(fresh.size>1)return "同步已触发；出现多个手动运行，无法可靠对应，请查看工作流"
                runId=uniqueNewRun(before,after)
            }
            val id=runId
            if(id!=null){
                val url="https://github.com/"+REPO+"/actions/runs/"+id
                val run=client.getJson("/actions/runs/"+id,token)
                val status=run.optString("status")
                if(status=="completed"){
                    val message=resultMessage(run.optString("conclusion","unknown"))
                    progress("分发工作流已结束，正在核对依赖…",url)
                    return message
                }
                progress(if(status=="in_progress")"同步执行中…" else "同步排队中…",url)
            }
            Thread.sleep(5000)
        }
        return "已触发同步；等待超时，工作流可能仍在运行，请查看运行状态"
    }
}
