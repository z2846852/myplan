package com.z2846852.mydev

object ArchivePath {
    private val kinds=setOf("belief","repositories","development","releases","diary","downloads")
    fun validRepo(repo:String):Boolean = repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) && repo.split('/').none{it=="."||it==".."}
    fun validKind(kind:String)=kind in kinds
    // Only user-authored records are eligible for upload. Legacy API dumps are disposable.
    fun syncableKind(kind:String)=kind=="belief"
    fun disposableKind(kind:String)=kind in setOf("repositories","development","releases","diary")
    fun syncablePath(path:String)=validPath(path)&&syncableKind(path.split('/')[2])
    fun validId(id:String)=id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    fun validPath(path:String):Boolean {
        val p=path.split('/')
        return p.size==5&&p[0]=="data"&&p[1]=="events"&&validKind(p[2])&&p[3].matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))&&p[4].endsWith(".json")&&validId(p[4].removeSuffix(".json"))
    }
}
