package com.z2846852.mykit

import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale

/** Account-bound first-run defaults, never a general public APK default. */
internal object FeatureUsageOwnerDefaults {
    const val PATH = "data/feature-usage/defaults-v1.json"
    const val MAX_BYTES = 2048
    private const val OWNER = "z2846852"
    private val appKeys = setOf("myplan", "mythink", "mywork", "replay")

    fun supports(app: FeatureUsageSync.App) = app.key in appKeys

    fun markerAllows(marker: JSONObject, app: FeatureUsageSync.App): Boolean {
        if (!supports(app)) return false
        if (marker.length() != 5 || marker.opt("schema") != 1 || marker.opt("owner") != OWNER ||
            marker.opt("collection") != true || marker.opt("upload") != true) return false
        val list = marker.optJSONArray("apps") ?: return false
        if (list.length() != appKeys.size) return false
        return List(list.length()) { list.opt(it) }.toSet() == appKeys
    }

    private fun id(value: Any?): Long? = when (value) {
        is Int -> value.toLong().takeIf { it > 0 }
        is Long -> value.takeIf { it > 0 }
        else -> null
    }

    fun sameAuthenticatedOwner(repo: JSONObject, actor: JSONObject): Boolean {
        val owner = repo.optJSONObject("owner") ?: return false
        val ownerId = id(owner.opt("id")) ?: return false
        return owner.optString("login").lowercase(Locale.ROOT) == OWNER &&
            actor.optString("login").lowercase(Locale.ROOT) == OWNER &&
            id(actor.opt("id")) == ownerId
    }

    enum class Choice { UNSET, ON, OFF }

    data class Axis(val enabled: Boolean, val choice: Choice, val legacyDirectory: Boolean) {
        fun mayEnable(): Boolean = !enabled && choice != Choice.OFF &&
            (choice == Choice.ON || !legacyDirectory)

    }

    data class Decision(val enableCollection: Boolean, val enableUpload: Boolean) {
        val changesAnything get() = enableCollection || enableUpload
    }

    fun decide(collection: Axis, upload: Axis): Decision {
        val startCollection = collection.mayEnable()
        return Decision(startCollection, collection.choice != Choice.OFF &&
            (collection.enabled || startCollection) && upload.mayEnable())
    }

    // This salt and fingerprint live only in app-private, non-backed-up settings. Neither is uploaded.
    fun retryKey(salt: String, credential: String): String {
        require(salt.length in 32..80 && credential.isNotBlank())
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        return digest.digest(credential.toByteArray(Charsets.UTF_8)).joinToString("") {
            "%02x".format(Locale.ROOT, it.toInt() and 255)
        }
    }

    fun rejectionStamp(day: LocalDate, credentialFingerprint: String): String = "$day/$credentialFingerprint"
}
