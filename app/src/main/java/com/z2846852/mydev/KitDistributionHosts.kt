package com.z2846852.mydev

/** Single registry used by installed-version lookup, release verification, and manifest tests. */
internal object KitDistributionHosts {
    data class Host(val apk:String,val workflow:String,val pkg:String)
    val hosts=mapOf(
        "myplan" to Host("MyDev-release.apk","build.yml","com.z2846852.mydev"),
        "mythink" to Host("MyThink-release.apk","build.yml","com.z2846852.mysoul"),
        "dual-sub-replay" to Host("DualSub-Replay.apk","personal-fast-apk.yml","com.z2846852.dualsubreplay"),
        "mywork" to Host("BodyTrace-release.apk","android.yml","com.z2846852.bodytrace"),
        "tablegame" to Host("TableGame-release.apk","android.yml","com.gamenest.app"),
        "bettergame" to Host("better-game-lab.apk","android.yml","com.z2846852.better"),
        "aw-android" to Host("ActivityWatch-personal.apk","build.yml","net.activitywatch.android"))
}
