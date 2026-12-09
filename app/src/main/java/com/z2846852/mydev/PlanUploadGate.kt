package com.z2846852.mydev

import java.util.concurrent.atomic.AtomicBoolean

/** One gate for all manual Git writes and queued Board uploads in this Activity. */
internal class PlanUploadGate {
    private val active=AtomicBoolean(false)
    fun get()=active.get()
    fun acquire()=active.compareAndSet(false,true)
    fun finish(){active.set(false)}
}

internal object PlanUploadStage {
    private val titles=listOf("读取远端","校对本地变更","提交 GitHub","核对回执")
    fun message(step:Int)=step.toString()+"/4 "+titles[step-1]
}
