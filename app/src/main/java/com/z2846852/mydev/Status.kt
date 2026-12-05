package com.z2846852.mydev

data class Run(val sha:String,val status:String,val conclusion:String,val url:String) {
    fun label() = if(status=="completed") conclusion.ifBlank{"结果未知"} else status.ifBlank{"状态未知"}
}
object Status {
    fun paired(build:Run?, test:Run?):String = when {
        build==null -> "没有构建记录"
        test==null -> "该提交尚无测试记录"
        build.sha.isBlank() || build.sha!=test.sha -> "提交不匹配"
        else -> test.label()
    }
    fun asset(name:String):String = when {
        name.endsWith(".apk",true) -> "APK"
        name.endsWith(".btpatch",true) -> "差分"
        else -> "其他"
    }
}

/** Counts are GitHub asset download events, not unique users or local installations. */
data class LatestRelease(val tag:String, val full:Long?, val delta:Long?, val url:String="",
    val fullMax:Long?=null,val deltaMax:Long?=null)
data class WorkflowChoice(val id:String?, val reason:String)
object DashboardStatus {
    fun choose(flows:List<Pair<String,String>>, configured:String?, test:Boolean):WorkflowChoice {
        if(!configured.isNullOrBlank()) {
            return if(flows.any{it.first==configured}) WorkflowChoice(configured,"")
            else WorkflowChoice(null,"配置失效")
        }
        fun score(name:String):Int {
            val path=name.substringAfterLast('/').substringBeforeLast(')').substringBeforeLast('.').lowercase()
            val words=Regex("[a-z0-9]+").findAll(name.lowercase()).map{it.value}.toSet()
            val testWords=setOf("test","tests","testing","quality","lint","qa","unittest","unit","instrumentation","pytest","regression","e2e")
            val buildWords=setOf("build","release","publish","package","apk","assemble")
            val hasTest=words.any{it in testWords}
            val hasBuild=words.any{it in buildWords}
            return if(test) {
                when {
                    path in setOf("quality","test","tests","autotest","auto-test","automated-tests","unit-tests","regression","e2e") -> 3
                    hasTest&&!hasBuild -> 2
                    else -> 0
                }
            } else {
                when {
                    path in setOf("build","android-build","apk","package")&&!hasTest -> 4
                    path in setOf("release","android-release","publish")&&!hasTest -> 3
                    hasBuild&&!hasTest -> 2
                    else -> 0
                }
            }
        }
        val ranked=flows.map{it to score(it.second)}.filter{it.second>0}
        val top=ranked.maxOfOrNull{it.second} ?: return WorkflowChoice(null,"未识别")
        val matches=ranked.filter{it.second==top}
        return if(matches.size==1) WorkflowChoice(matches.first().first.first,"") else WorkflowChoice(null,"待配置")
    }
    fun counts(assets:List<Pair<String,Long>>):Pair<Long?,Long?> {
        fun sum(kind:String):Long? {
            val matching=assets.filter{Status.asset(it.first)==kind}
            return if(matching.isEmpty()||matching.any{it.second<0}) null else matching.sumOf{it.second}
        }
        return sum("APK") to sum("差分")
    }
    // Each flag uses a single asset, never a sum across different update paths.
    fun maximums(assets:List<Pair<String,Long>>):Pair<Long?,Long?> {
        fun max(kind:String)=assets.filter{Status.asset(it.first)==kind&&it.second>=0}.maxOfOrNull{it.second}
        return max("APK") to max("差分")
    }
    fun downloadChecks(release:LatestRelease,threshold:Int=2):Pair<Boolean,Boolean> {
        require(threshold>=1)
        return ((release.fullMax?:-1L)>=threshold.toLong()) to ((release.deltaMax?:-1L)>=threshold.toLong())
    }
    // Keep all dashboard cells single-line; the full status remains in details/accessibility.
    fun compactDownloads(count:Long?):String=count?.toString()?:"—"
    fun compactRun(status:String):String=when(status){
        "通过" -> "✓"
        "失败","读取失败" -> "×"
        "运行中","排队中" -> "?"
        "已取消","已跳过","无记录","待配置","配置失效","未识别" -> "—"
        else -> "?"
    }
    // Active or failed builds take precedence over download counts from older releases.
    fun compactBuild(status:String,release:LatestRelease?,releaseError:String?):String {
        if(status in setOf("运行中","排队中","失败","读取失败"))return compactRun(status)
        if(releaseError!=null)return "?"
        if(release!=null&&(release.full!=null||release.delta!=null||release.fullMax!=null||release.deltaMax!=null))return "✓ ✓"
        return compactRun(status)
    }
    fun pushedTime(value:String,full:Boolean=false,zone:java.util.TimeZone=java.util.TimeZone.getDefault()):String {
        if(value.isBlank())return "—"
        return runCatching {
            val parser=java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",java.util.Locale.ROOT).apply {
                timeZone=java.util.TimeZone.getTimeZone("UTC");isLenient=false
            }
            val date=parser.parse(value)?:return "—"
            java.text.SimpleDateFormat(if(full)"yyyy-MM-dd HH:mm:ss" else "dd'日'HH",java.util.Locale.ROOT).apply {
                timeZone=zone
            }.format(date)
        }.getOrDefault("—")
    }
    fun downloads(count:Long?):String=when {
        count==null -> "—"
        count==0L -> "未下载"
        else -> "已下载\n"+count+" 次"
    }
    fun runLabel(run:Run?, reason:String=""):String=when(run?.label()) {
        "success" -> "通过"
        "failure","timed_out","startup_failure","action_required" -> "失败"
        "in_progress" -> "运行中"
        "queued","requested","waiting","pending" -> "排队中"
        "cancelled" -> "已取消"
        "skipped" -> "已跳过"
        "neutral" -> "中性"
        null -> reason.ifBlank{"无记录"}
        else -> run.label()
    }
}
