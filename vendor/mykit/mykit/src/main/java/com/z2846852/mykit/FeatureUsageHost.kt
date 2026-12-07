package com.z2846852.mykit

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

/** One instance per process/app, owned with its application context. All I/O is serialized off main. */
class FeatureUsageHost<E>(context: Context, type: Class<E>, private val app: FeatureUsageSync.App)
    where E : Enum<E>, E : FeatureUsage.Feature {
    private val application = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private val directory = File(application.noBackupFilesDir, "feature-usage-sync-v1")
    private val defaultsDirectory = File(application.noBackupFilesDir, "feature-usage-defaults-v1")
    private val legacyCollectionDirectory = File(application.noBackupFilesDir, "feature-usage-v1")
    private val collector = FeatureUsage(type, FeatureUsageFiles(application), object : Clock() {
        override fun getZone(): ZoneId = ZoneId.systemDefault()
        override fun withZone(zone: ZoneId): Clock = Clock.system(zone)
        override fun instant(): Instant = Instant.now()
    })

    data class State(val enabled: Boolean, val syncEnabled: Boolean,
                     val days: Map<LocalDate, Map<String, Int>>, val lastChecked: LocalDate?)

    fun record(event: E) { worker.execute { runCatching { if (collectionEnabled()) collector.record(event) } } }

    /** Count an observed day; owner verification and normal daily sync never block the UI. */
    fun onOpen(token: String) {
        worker.execute {
            runCatching { if (collectionEnabled()) collector.markObserved() }
            requestOwnerDefaults(token)
            runCatching { maybeSync(token) }
        }
    }

    /** A credential settings flow can refresh toggles when the asynchronous check finishes. */
    fun applyOwnerDefaults(token: String, done: (Result<State>) -> Unit) {
        worker.execute { requestOwnerDefaults(token) { checked -> done(checked.mapCatching { state() }) } }
    }

    private var defaultCredential: String? = null
    private val pendingDefaults = mutableMapOf<String, MutableList<(Result<Unit>) -> Unit>>()
    private var lastTransientDefault: Pair<String, Long>? = null

    private fun requestOwnerDefaults(token: String, done: ((Result<Unit>) -> Unit)? = null) {
        if (token.isBlank() || !FeatureUsageOwnerDefaults.supports(app)) {
            defaultCredential = null
            done?.invoke(Result.success(Unit))
            return
        }
        val attempt = runCatching {
            if (readSmall("verified", defaultsDirectory) == "v1" || !defaultDecision().changesAnything) null else {
                val salt = readSmall("retry-salt", defaultsDirectory) ?: UUID.randomUUID().toString()
                    .also { writeSmall("retry-salt", it, defaultsDirectory) }
                val key = FeatureUsageOwnerDefaults.retryKey(salt, token)
                defaultCredential = key
                val dateStamp = FeatureUsageOwnerDefaults.rejectionStamp(LocalDate.now(), key)
                val elapsed = android.os.SystemClock.elapsedRealtime()
                val backoff = lastTransientDefault?.let { (candidate, timestamp) ->
                    candidate == key && elapsed - timestamp in 0 until 60_000
                } == true
                if (backoff || readSmall("rejected", defaultsDirectory) == dateStamp) null else key to dateStamp
            }
        }.getOrElse { done?.invoke(Result.failure(it)); return }

        if (attempt == null) {
            done?.invoke(Result.success(Unit))
            return
        }
        val (key, dateStamp) = attempt
        pendingDefaults[key]?.let { waiters -> done?.let(waiters::add); return }
        pendingDefaults[key] = mutableListOf<(Result<Unit>) -> Unit>().apply { done?.let(::add) }
        network.execute {
            val verified = runCatching {
                try {
                    GitHubFeatureUsageDiary(application, token).authorizesDefaults(app)
                } catch (e: GitHubClient.HttpError) {
                    if (e.status in listOf(401, 403, 404) && e.retryAfter.isNullOrBlank()) false else throw e
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: org.json.JSONException) {
                    false
                }
            }
            worker.execute complete@ {
                val waiters = pendingDefaults.remove(key).orEmpty()
                if (key != defaultCredential) {
                    waiters.forEach { it(Result.success(Unit)) }
                    return@complete
                }
                val result = verified.mapCatching { allowed ->
                    if (!allowed) {
                        writeSmall("rejected", dateStamp, defaultsDirectory)
                    } else {
                        // Re-read user choices: a toggle may have changed during the network request.
                        val change = defaultDecision()
                        if (change.enableCollection) collector.setEnabled(true)
                        if (change.enableUpload) {
                            writeSmall("enabled", "on")
                            uploadsAllowed = true
                        }
                        writeSmall("verified", "v1", defaultsDirectory)
                        runCatching { maybeSync(token) }
                    }
                    Unit
                }
                if (result.isFailure) lastTransientDefault = key to android.os.SystemClock.elapsedRealtime()
                waiters.forEach { it(result) }
            }
        }
    }

    private fun maybeSync(token: String) {
        if (token.isBlank()) return
        val today = LocalDate.now()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - attemptedAt in 0 until 60_000) return
        if (uploadEnabled() && readSmall("checked") != today.toString() && !syncing) {
            attemptedAt = now
            startSync(token, today) { }
        }
    }

    private fun choice(name: String): FeatureUsageOwnerDefaults.Choice = when (readSmall(name, defaultsDirectory)) {
        "on" -> FeatureUsageOwnerDefaults.Choice.ON
        "off" -> FeatureUsageOwnerDefaults.Choice.OFF
        null -> FeatureUsageOwnerDefaults.Choice.UNSET
        else -> throw IOException("功能统计设置无法读取")
    }

    private fun collectionEnabled() = collector.isEnabled && choice("collection") != FeatureUsageOwnerDefaults.Choice.OFF
    private fun uploadEnabled() = flag("enabled") && collectionEnabled() && choice("upload") != FeatureUsageOwnerDefaults.Choice.OFF

    private fun defaultDecision() = FeatureUsageOwnerDefaults.decide(
        FeatureUsageOwnerDefaults.Axis(collector.isEnabled, choice("collection"), legacyCollectionDirectory.isDirectory),
        FeatureUsageOwnerDefaults.Axis(flag("enabled"), choice("upload"), directory.isDirectory)
    )

    private fun setChoice(name: String, value: Boolean) =
        writeSmall(name, if (value) "on" else "off", defaultsDirectory)

    private var attemptedAt = -60_000L
    private var syncing = false
    @Volatile private var uploadsAllowed = true
    @Volatile private var writeEpoch = 0L

    private fun flag(name: String): Boolean = File(directory, name).isFile()

    private fun readSmall(name: String, folder: File = directory): String? {
        val file = File(folder, name)
        return try {
            AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { reader ->
                val value = reader.readLine()
                if (value == null || value.length !in 1..80 || reader.read() != -1) {
                    throw IOException("功能统计本机设置无法读取")
                }
                value
            }
        } catch (e: FileNotFoundException) {
            if (file.exists() || File(file.path + ".bak").exists()) throw e
            null
        }
    }

    private fun writeSmall(name: String, text: String, folder: File = directory) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("无法创建统计设置目录")
        val file = AtomicFile(File(folder, name))
        val stream = file.startWrite()
        try {
            stream.write((text + "\n").toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun remove(name: String) {
        val raw = File(directory, name)
        AtomicFile(raw).delete()
        if (raw.exists() || File(raw.path + ".bak").exists() || File(raw.path + ".new").exists()) {
            throw IOException("无法删除统计设置")
        }
    }

    private fun installation(): String = readSmall("installation") ?: UUID.randomUUID().toString()
        .also { writeSmall("installation", it) }

    private fun state(): State = State(collectionEnabled(), uploadEnabled(), collector.snapshot(),
        readSmall("checked")?.let(LocalDate::parse))

    /** Callbacks run on the worker; host views should post results to their own main thread. */
    fun snapshot(done: (Result<State>) -> Unit) = submit(done) { state() }

    fun setCollection(enabled: Boolean, done: (Result<State>) -> Unit) = submit(done) {
        setChoice("collection", enabled)
        if (!enabled) {
            setChoice("upload", false)
            uploadsAllowed = false
            writeEpoch++
            remove("enabled")
        }
        collector.setEnabled(enabled)
        state()
    }

    fun setCloudSync(enabled: Boolean, done: (Result<State>) -> Unit) = submit(done) {
        if (enabled) {
            require(collectionEnabled()) { "请先开启本机统计" }
            setChoice("upload", true)
            writeSmall("enabled", "on")
            uploadsAllowed = true
        } else {
            setChoice("upload", false)
            uploadsAllowed = false
            writeEpoch++
            remove("enabled")
        }
        state()
    }

    /** Previously synchronized totals remain in the private repository and its Git history. */
    fun clearLocal(done: (Result<State>) -> Unit) = submit(done) {
        writeEpoch++
        collector.clear()
        // Future counts start a new installation tally instead of losing them to max merge.
        remove("installation")
        remove("checked")
        state()
    }

    fun interface Success<T> { fun accept(value: T) }
    fun interface Failure { fun accept(message: String) }

    fun snapshot(success: Success<State>, failure: Failure) = snapshot(callback(success, failure))

    fun applyOwnerDefaults(token: String, success: Success<State>, failure: Failure) =
        applyOwnerDefaults(token, callback(success, failure))

    fun setCollection(enabled: Boolean, success: Success<State>, failure: Failure) =
        setCollection(enabled, callback(success, failure))

    fun setCloudSync(enabled: Boolean, success: Success<State>, failure: Failure) =
        setCloudSync(enabled, callback(success, failure))

    fun syncNow(token: String, success: Success<Pair<State, FeatureUsageSync.WriteResult>>, failure: Failure) =
        syncNow(token, callback(success, failure))

    private fun <T> callback(success: Success<T>, failure: Failure): (Result<T>) -> Unit =
        { result -> result.fold(success::accept) { failure.accept(it.message ?: "统计操作失败") } }

    fun syncNow(token: String, done: (Result<Pair<State, FeatureUsageSync.WriteResult>>) -> Unit) {
        worker.execute { startSync(token, LocalDate.now(), done) }
    }

    private fun startSync(token: String, now: LocalDate, done: (Result<Pair<State, FeatureUsageSync.WriteResult>>) -> Unit) {
        val snapshot = runCatching {
            require(!syncing) { "统计正在同步" }
            require(uploadEnabled()) { "请先开启私有同步" }
            require(token.isNotBlank()) { "请先配置可访问私有 My Diary 的 PAT" }
            collector.snapshot()
        }.getOrElse { done(Result.failure(it)); return }
        if (snapshot.keys.none { it < now }) {
            done(runCatching {
                writeSmall("checked", now.toString())
                state() to FeatureUsageSync.WriteResult.NO_COMPLETED_DAYS
            })
            return
        }
        val id = runCatching { installation() }.getOrElse { done(Result.failure(it)); return }
        syncing = true
        val epoch = writeEpoch
        network.execute {
            val result = runCatching {
                val diary = GitHubFeatureUsageDiary(application, token) {
                    uploadsAllowed && writeEpoch == epoch
                }
                FeatureUsageSync.reconcile(diary, app, id, snapshot, now)
            }
            worker.execute {
                syncing = false
                done(result.mapCatching { write ->
                    if (uploadsAllowed && writeEpoch == epoch && uploadEnabled()) writeSmall("checked", now.toString())
                    state() to write
                })
            }
        }
    }

    private inline fun <T> submit(crossinline done: (Result<T>) -> Unit, crossinline action: () -> T) {
        worker.execute { done(runCatching { action() }) }
    }
}
