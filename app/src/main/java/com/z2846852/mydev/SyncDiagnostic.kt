package com.z2846852.mydev

import java.io.IOException

class SyncHttpError(val status:Int, val detail:String, val retryAfter:String?, val limited:Boolean, val requestId:String?=null):IOException(
    SyncDiagnostic.message(status,detail,retryAfter,limited,requestId)
)
object SyncDiagnostic {
    fun boardRefreshMessage(error:Throwable):String{
        val reason=when(error){
            is com.z2846852.mykit.GitHubClient.HttpError -> when(error.status){
                401 -> "HTTP 401：PAT 无效或过期"
                403 -> "HTTP 403：检查私有 My Diary 读取权限或 GitHub 限流"
                404 -> "HTTP 404：检查 My Diary 私有仓库授权、分支及需求文件"
                429 -> "HTTP 429：GitHub 限流"
                else -> "HTTP "+error.status
            }
            is java.io.IOException -> "网络连接或读取失败"
            is org.json.JSONException, is IllegalArgumentException -> "中央看板数据或配置校验失败"
            else -> "读取异常："+error.javaClass.simpleName
        }
        // Never surface raw exception bodies: they may contain private requirement data.
        return "刷新失败："+reason+"；保留旧缓存"
    }
    fun shouldStop(status:Int,limited:Boolean=false)=limited||status in setOf(401,403,404,429)
    fun message(status:Int,detail:String="",retryAfter:String?=null,limited:Boolean=false,requestId:String?=null):String {
        val advice=when {
            limited||status==429 -> "GitHub 限流，稍后重试；已成功上传的记录不会重复提交"
            status==401 -> "PAT 无效或已过期，请重新设置"
            status==403 -> "写权限不足或分支规则拒绝；检查 PAT 的目标仓库授权及 Contents: Read and write"
            status==404 -> "目标仓库、分支不存在或 PAT 未授权；检查仓库名称和权限"
            status==409 -> "提交冲突；保留本地记录，重试"
            status==422 -> "GitHub 拒绝该文件或请求；查看下方原始原因"
            status>=500 -> "GitHub 服务异常，稍后重试"
            else -> "上传请求未成功"
        }
        return "HTTP $status · $advice"+(if(detail.isBlank())"" else "\nGitHub: $detail")+
            (retryAfter?.let{"\nRetry-After: $it"}?:"")+(requestId?.let{"\nRequest ID: $it"}?:"")
    }
}
