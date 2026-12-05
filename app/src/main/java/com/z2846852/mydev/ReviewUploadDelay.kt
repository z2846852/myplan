package com.z2846852.mydev

internal class ReviewUploadDelay {
    private var changedAt:Long?=null
    fun changed(now:Long){changedAt=now}
    fun remaining(now:Long,waitMs:Long=WAIT_MS):Long?=changedAt?.let{(waitMs-(now-it)).coerceAtLeast(0L)}
    fun cancel(){changedAt=null}
    companion object { const val WAIT_MS=120_000L }
}

internal object BoardSyncTiming {
    val uploadOptions=listOf(1,2,3,5,10,15,30,60)
    val refreshOptions=listOf(0,1,2,5,10,15,30,60)
    fun upload(value:Int)=if(value in uploadOptions)value else 2
    fun refresh(value:Int)=if(value in refreshOptions)value else 10
    fun shouldAutoRefresh(lastSuccess:Long,now:Long,minutes:Int,lastAttempt:Long?,elapsed:Long):Boolean {
        if(minutes<=0)return false
        if(lastAttempt!=null&&elapsed-lastAttempt<60_000L)return false
        return lastSuccess<=0L||lastSuccess>now||now-lastSuccess>=minutes*60_000L
    }
}
