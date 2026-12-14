package com.z2846852.mydev

import java.util.Locale

/** Hidden repositories are excluded from dashboard and all refresh modes; discovery remains intact for settings. */
internal object BulkRefreshPolicy {
    fun key(value:String):String=value.lowercase(Locale.ROOT)
    const val LEGACY_SOUL="z2846852/mysoul"
    const val ACTIVE_THINK="z2846852/mythink"
    const val LEGACY_DEV="z2846852/mydev"
    const val ACTIVE_PLAN="z2846852/myplan"
    const val BODY_REPO="z2846852/mywork"
    const val BODY_LABEL="My Body"
    fun isRetired(repo:String)=key(repo) in setOf(LEGACY_SOUL,LEGACY_DEV)
    fun preferenceKey(account:String)="dev_bulk_excluded/"+key(account)
    fun currentProject(repo:String):String=when(key(repo)){LEGACY_SOUL->ACTIVE_THINK;LEGACY_DEV->ACTIVE_PLAN;else->repo}
    fun displayName(repo:String):String=when(key(currentProject(repo))){ACTIVE_THINK->"My Think";ACTIVE_PLAN->"My Plan";BODY_REPO->BODY_LABEL;else->repo.substringAfter('/')}
    fun includeSuccessor(account:String):Boolean=key(account)=="z2846852"
    fun migrationExclusions(account:String,excluded:Set<String>,firstPass:Boolean):Set<String>{
        if(!includeSuccessor(account))return excluded
        val normalized=excluded.map(::key).toSet()+setOf(LEGACY_SOUL,LEGACY_DEV)
        return if(firstPass)normalized-setOf(ACTIVE_THINK,ACTIVE_PLAN) else normalized
    }
    fun visible(ordered:List<String>,excluded:Set<String>):List<String> =
        ordered.filterNot{isRetired(it)||key(it) in excluded}
    fun targets(ordered:List<String>,excluded:Set<String>):List<String> = visible(ordered,excluded)
    fun choices(discovered:List<String>,excluded:Set<String>):List<String> =
        (discovered+excluded.sorted()).filterNot(::isRetired).distinctBy{key(it)}.sortedBy{key(it)}
}
