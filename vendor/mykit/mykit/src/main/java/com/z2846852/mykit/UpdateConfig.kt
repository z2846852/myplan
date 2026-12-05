package com.z2846852.mykit

data class UpdateConfig(
    val repository: String,
    val tagPrefix: String,
    val apkAsset: String,
    val manifestAsset: String,
    val requiresToken: Boolean = true
) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        require(repository.split('/').none { it == "." || it == ".." })
        require(tagPrefix.isNotEmpty() && tagPrefix.matches(Regex("[A-Za-z0-9._-]+")))
        require(apkAsset.endsWith(".apk") && manifestAsset.endsWith(".json"))
        require(listOf(apkAsset,manifestAsset).all { it.matches(Regex("[A-Za-z0-9._-]+")) })
    }
    fun parseVersion(tag: String): Int {
        require(tag.startsWith(tagPrefix)) { "Release 版本前缀不匹配" }
        val suffix = tag.removePrefix(tagPrefix)
        require(suffix.matches(Regex("[0-9]+"))) { "Release 版本号无效" }
        return suffix.toInt().also { require(it > 0) }
    }
}
