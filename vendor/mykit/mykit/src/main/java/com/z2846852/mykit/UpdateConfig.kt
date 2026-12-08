package com.z2846852.mykit

data class UpdateConfig(
    val repository: String,
    val tagPrefix: String,
    val apkAsset: String,
    val manifestAsset: String,
    val requiresToken: Boolean = true,
    val preferSystemInstaller: Boolean = false
) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        require(repository.split('/').none { it == "." || it == ".." })
        require(tagPrefix.isNotEmpty() && tagPrefix.matches(Regex("[A-Za-z0-9._-]+")))
        require(apkAsset.endsWith(".apk") && manifestAsset.endsWith(".json"))
        require(listOf(apkAsset,manifestAsset).all { it.matches(Regex("[A-Za-z0-9._-]+")) })
    }
    fun latestManifestUrl(): String = "https://github.com/"+repository+"/releases/latest/download/"+manifestAsset
    fun latestApkUrl(): String = "https://github.com/"+repository+"/releases/latest/download/"+apkAsset
    fun pinnedAssetUrl(version:Int,name:String):String {
        require(version>0 && name.matches(Regex("[A-Za-z0-9_.-]+")) && name!="." && name!="..")
        return "https://github.com/"+repository+"/releases/download/"+tagPrefix+version+"/"+name
    }
    fun validateManifest(schema:Int,version:Int,asset:String):Int {
        require(schema==1 && version>0 && asset==apkAsset){"更新索引格式、版本或 APK 名称无效"}
        return version
    }
    // Only transport errors permit fallback; malformed metadata or integrity failures do not.
    internal fun <T> resolveRelease(direct:()->T,api:()->T):T {
        if(requiresToken)return api()
        try{return direct()}catch(e:java.io.IOException){
            try{return api()}catch(f:java.io.IOException){
                f.addSuppressed(e);throw f
            }
        }
    }
    fun parseVersion(tag: String): Int {
        require(tag.startsWith(tagPrefix)) { "Release 版本前缀不匹配" }
        val suffix = tag.removePrefix(tagPrefix)
        require(suffix.matches(Regex("[0-9]+"))) { "Release 版本号无效" }
        return suffix.toInt().also { require(it > 0) }
    }
}
