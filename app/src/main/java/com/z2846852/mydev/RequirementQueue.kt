package com.z2846852.mydev

/** Issue lifecycle is independent from test evidence. A closed unplanned issue is not done. */
internal data class QueueTicket(
    val number:Int, val title:String, val url:String, val labels:Set<String>,
    val state:String, val reason:String
){
    val isTask:Boolean get()="soul:task" in labels
    val isRequirement:Boolean get()=isTask || title.startsWith("[NEW] ") ||
        labels.any{it.startsWith("soul:")}
    val status:String get()=when{
        state=="closed" && reason=="completed"->"已完成"
        state=="closed" && reason=="not_planned"->"已搁置"
        state=="closed"->"已关闭·原因未知"
        "soul:blocked" in labels->"阻塞"
        "soul:review" in labels->"待验收"
        "soul:in-progress" in labels->"开发中"
        "soul:ready" in labels->"待开发"
        else->"待拆解"
    }
    val pending:Boolean get()=state!="closed"
    val displayTitle:String get()=title.removePrefix("[NEW] ")
}
internal data class QueueSummary(val requirements:Int,val pending:Int,val completed:Int,val tasks:Int,val pendingTasks:Int){
    companion object{
        fun from(tickets:List<QueueTicket>):QueueSummary{
            val rows=tickets.filter{it.isRequirement}
            val req=rows.filterNot{it.isTask}
            val tasks=rows.filter{it.isTask}
            return QueueSummary(req.size,req.count{it.pending},req.count{it.status=="已完成"},tasks.size,tasks.count{it.pending})
        }
    }
}
