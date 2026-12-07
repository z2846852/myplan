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
    private val collector = FeatureUsage(type, FeatureUsageFiles(application), object : Clock() {
        override fun getZone(): ZoneId = ZoneId.systemDefault()
        override fun withZone(zone: ZoneId): Clock = Clock.system(zone)
        override fun instant(): Instant = Instant.now()
    })

    data class State(val enabled: Boolean, val syncEnabled: Boolean,
                     val days: Map<LocalDate, Map<String, Int>>, val lastChecked: LocalDate?)

    fun record(event: E) { worker.execute { runCatching { collector.record(event) } } }

    /** Count an observed day and retry sync on reopening, at most one successful check per date. */
    fun onOpen(token: String) {
        worker.execute {
            runCatching { collector.markObserved() }
            if (token.isBlank()) return@execute
            val today = LocalDate.now()
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - attemptedAt in 0 until 60_000) return@execute
            runCatching {
                if (flag("enabled") && readSmall("checked") != today.toString() && !syncing) {
                    attemptedAt = now
                    startSync(token, today) { }
                }
            }
        }
    }

    private var attemptedAt = -60_000L
    private var syncing = false
    @Volatile private var uploadsAllowed = true
    @Volatile private var writeEpoch = 0L

    private fun flag(name: String): Boolean = File(directory, name).isFile()

    private fun readSmall(name: String): String? {
        val file = File(directory, name)
        return try {
            AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readLine()?.takeIf { s -> s.length in 1..80 } }
        } catch (e: FileNotFoundException) {
            if (file.exists() || File(file.path + ".bak").exists()) throw e
            null
        }
    }

    private fun writeSmall(name: String, text: String) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建统计设置目录")
        val file = AtomicFile(File(directory, name))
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

    private fun state(): State = State(collector.isEnabled, flag("enabled"), collector.snapshot(),
        readSmall("checked")?.let(LocalDate::parse))

    /** Callbacks run on the worker; host views should post results to their own main thread. */
    fun snapshot(done: (Result<State>) -> Unit) = submit(done) { state() }

    fun setCollection(enabled: Boolean, done: (Result<State>) -> Unit) = submit(done) {
        if (!enabled) { uploadsAllowed = false; writeEpoch++; remove("enabled") }
        collector.setEnabled(enabled)
        state()
    }

    fun setCloudSync(enabled: Boolean, done: (Result<State>) -> Unit) = submit(done) {
        if (enabled) {
            require(collector.isEnabled) { "请先开启本机统计" }
            writeSmall("enabled", "on")
            uploadsAllowed = true
        } else { uploadsAllowed = false; writeEpoch++; remove("enabled") }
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
            require(flag("enabled") && collector.isEnabled) { "请先开启私有同步" }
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
                    if (uploadsAllowed && writeEpoch == epoch && flag("enabled")) writeSmall("checked", now.toString())
                    state() to write
                })
            }
        }
    }

    private inline fun <T> submit(crossinline done: (Result<T>) -> Unit, crossinline action: () -> T) {
        worker.execute { done(runCatching { action() }) }
    }
}
