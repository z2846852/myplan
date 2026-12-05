package com.z2846852.mydev

import java.util.Locale

/** Hidden repositories are excluded from dashboard and all refresh modes; discovery remains intact for settings. */
internal object BulkRefreshPolicy {
    fun key(value:String):String=value.lowercase(Locale.ROOT)
    const val LEGACY_SOUL="z2846852/mysoul"
    const val ACTIVE_THINK="z2846852/mythink"
    fun preferenceKey(account:String)="dev_bulk_excluded/"+key(account)
    fun currentProject(repo:String):String=if(key(repo)==LEGACY_SOUL)ACTIVE_THINK else repo
    fun displayName(repo:String):String=if(key(currentProject(repo))==ACTIVE_THINK)"My Think" else repo.substringAfter('/')
    fun includeSuccessor(account:String):Boolean=key(account)=="z2846852"
    fun migrationExclusions(account:String,excluded:Set<String>,firstPass:Boolean):Set<String>{
        if(!includeSuccessor(account))return excluded
        val normalized=excluded.map(::key).toSet()+LEGACY_SOUL
        return if(firstPass)normalized-ACTIVE_THINK else normalized
    }
    fun visible(ordered:List<String>,excluded:Set<String>):List<String> =
        ordered.filterNot{key(it) in excluded}
    fun targets(ordered:List<String>,excluded:Set<String>):List<String> = visible(ordered,excluded)
    fun choices(discovered:List<String>,excluded:Set<String>):List<String> =
        (discovered+excluded.sorted()).distinctBy{key(it)}.sortedBy{key(it)}
}
