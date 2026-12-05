package com.z2846852.mydev

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.z2846852.mykit.GitHubClient
import com.z2846852.mykit.SecureStore
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray
import org.json.JSONObject

internal object RepoWatch {
    internal const val PERIODIC = 916001
    internal const val IMMEDIATE = 916002
    private const val NOTIFICATION = 916003
    private const val CHANNEL = "github_repo_watch_v1"
    private const val DEFAULT_OWNER = "z2846852"
    const val OPEN_REPORT = "com.z2846852.mydev.open_repo_watch"
    val options = listOf(0, 30, 60, 120)

    private fun prefs(context: Context) = context.getSharedPreferences("repo_watch_v1", Context.MODE_PRIVATE)
    private fun device(context: Context) = context.getSharedPreferences("dev", Context.MODE_PRIVATE)
    private fun owner(context: Context) = device(context).getString("owner", DEFAULT_OWNER) ?: DEFAULT_OWNER
    fun minutes(context: Context) = prefs(context).getInt("interval", 30).let { if (it in options) it else 30 }
    fun notifyCommits(context: Context) = prefs(context).getBoolean("notify_commits", false)
    private fun scheduler(context: Context) = context.getSystemService(JobScheduler::class.java)
    private fun builder(context: Context, id: Int) =
        JobInfo.Builder(id, ComponentName(context, RepoWatchJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

    fun ensureScheduled(context: Context): Boolean = runCatching {
        val scheduler = scheduler(context)
        val mins = minutes(context)
        if (mins == 0) {
            scheduler.cancel(PERIODIC)
            return true
        }
        val interval = mins * 60_000L
        if (scheduler.getPendingJob(PERIODIC)?.intervalMillis == interval) return true
        scheduler.schedule(builder(context, PERIODIC)
            .setPeriodic(interval, 5 * 60_000L)
            .setPersisted(true)
            .build()) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)

    fun configure(context: Context, duration: Int, changes: Boolean): Boolean {
        require(duration in options)
        prefs(context).edit().putInt("interval", duration).putBoolean("notify_commits", changes).apply()
        return ensureScheduled(context)
    }

    fun manual(context: Context): Boolean = runCatching {
        val scheduler = scheduler(context)
        scheduler.getPendingJob(IMMEDIATE) != null ||
            scheduler.schedule(builder(context, IMMEDIATE).build()) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)

    fun report(context: Context, account: String): JSONObject =
        decode(prefs(context).getString("report/" + BulkRefreshPolicy.key(account), null))

    private fun decode(raw: String?) =
        if (raw == null) JSONObject() else runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

    private fun maxText(value: String, max: Int) = value.replace(Regex("[\\p{Cntrl}]+"), " ").trim().take(max)
    private fun normalizePrefs(context: Context, account: String, names: List<RepoMeta>): List<RepoMeta> {
        val d = device(context)
        val denied = d.getStringSet(BulkRefreshPolicy.preferenceKey(account), emptySet()).orEmpty()
        val hidden = BulkRefreshPolicy.migrationExclusions(account, denied, !d.getBoolean("think_roster_v1", false))
        val entries = if (BulkRefreshPolicy.includeSuccessor(account) &&
            names.none { BulkRefreshPolicy.key(it.name) == BulkRefreshPolicy.ACTIVE_THINK }
        ) names + RepoMeta(BulkRefreshPolicy.ACTIVE_THINK, "", "main") else names
        return entries.filter { BulkRefreshPolicy.key(it.name) !in hidden }
            .distinctBy { BulkRefreshPolicy.key(it.name) }
            .sortedWith(compareByDescending<RepoMeta> { it.pushedAt }.thenBy { it.name })
    }

    internal data class Run(val workflow: Long, val sequence: Long, val attempt: Int,
        val title: String, val state: String, val number: Int, val label: String)

    internal val failures = setOf("failure", "timed_out", "startup_failure", "action_required", "stale")

    /** Ignore running/skipped/cancelled runs; the latest decisive outcome is sufficient. */
    internal fun latestOutcomes(runs: List<Run>) = runs
        .filter { it.workflow > 0 && (it.state == "success" || it.state in failures) }
        .sortedWith(compareByDescending<Run> { it.sequence }.thenByDescending { it.attempt })
        .distinctBy { it.workflow }

    /** First fetch is a quiet baseline; repeated reds remain one incident until a success. */
    internal fun shouldNotify(previous: String?, run: Run, baseline: Boolean): Boolean =
        baseline && run.state in failures && previous != run.state

    private fun readRuns(client: GitHubClient, ref: String, token: String): List<Run> {
        val branch = URLEncoder.encode(ref, "UTF-8")
        val data = client.getJson("/actions/runs?branch=$branch&per_page=30", token)
            .getJSONArray("workflow_runs")
        val rows = (0 until data.length()).map { data.getJSONObject(it) }.filter { it.optString("status") == "completed" }
        return latestOutcomes(rows.map { o -> Run(o.optLong("workflow_id"), o.optLong("id"),
            o.optInt("run_attempt", 1), maxText(o.optString("name", "Actions"), 90),
            o.optString("conclusion"), o.optInt("run_number"), maxText(o.optString("display_title"), 100)) })
    }

    private fun stateLabel(state: String) = when (state) {
        "failure" -> "失败"
        "timed_out" -> "超时"
        "startup_failure" -> "启动失败"
        "action_required" -> "需要处理"
        "stale" -> "已过期"
        else -> state
    }

    private fun recent(client: GitHubClient, ref: String, token: String): JSONArray {
        val commits = client.recentCommits(ref, token)
        val publicMetadata = JSONArray()
        for (i in 0 until commits.length().coerceAtMost(10)) {
            val row = commits.getJSONObject(i)
            val commit = row.optJSONObject("commit")
            val title = commit?.optString("message").orEmpty().lineSequence().firstOrNull().orEmpty()
            publicMetadata.put(JSONObject().put("id", row.getString("sha")).put("subject", maxText(title, 180))
                .put("date", commit?.optJSONObject("committer")?.optString("date").orEmpty()))
        }
        return publicMetadata
    }

    private fun readProblem(error: Exception): String = when (error) {
        is GitHubClient.HttpError -> when (error.status) {
            401 -> "GitHub 凭据失效"
            403, 429 -> "GitHub 限流或没有读取权限"
            404 -> "无读取权限或仓库/分支不存在"
            409 -> "空仓库"
            else -> "GitHub HTTP " + error.status
        }
        else -> "网络或响应异常"
    }

    data class Scan(val account: String, val state: JSONObject, val report: JSONObject,
        val alerts: List<String>)

    /** Performs reads only, all off the main thread. */
    fun read(context: Context, stillActive: () -> Boolean): Scan? {
        if (!stillActive()) return null
        val account = owner(context)
        if (!account.matches(Regex("[A-Za-z0-9-]{1,39}"))) return null
        val alertCommits = notifyCommits(context)
        val cache = DashboardCache(context)
        val token = runCatching { SecureStore(context, "dev_vault", "dev_token_v1").read("pat").orEmpty() }.getOrDefault("")
        val prior = decode(prefs(context).getString("state/" + BulkRefreshPolicy.key(account), null))
        var capped = 0
        var listError: String? = null
        val rows = try {
            val discovery = cache.repos(account) ?: run {
                val source = Source(context, token)
                source.repos(account).map { RepoMeta(it, source.repoPushedAt[it].orEmpty(), source.repoBranches[it].orEmpty()) }
            }
            val visible = normalizePrefs(context, account, discovery)
            val limit = if (token.isBlank()) 8 else 40
            capped = (visible.size - limit).coerceAtLeast(0)
            visible.take(limit)
        } catch (e: Exception) {
            listError = readProblem(e)
            emptyList()
        }
        val repoReports = JSONArray()
        val next = decode(prior.toString())
        val alerts = mutableListOf<String>()
        var errors = 0
        for (meta in rows) {
            if (!stillActive()) return null
            val key = BulkRefreshPolicy.key(meta.name)
            val previous = prior.optJSONObject(key) ?: JSONObject()
            val record = decode(previous.toString())
            val problems = JSONArray()
            val hints = mutableListOf<String>()
            val client = GitHubClient(context, meta.name)
            val ref = meta.branch.ifBlank { "main" }
            var commits = previous.optJSONArray("commits") ?: JSONArray()
            try {
                commits = recent(client, ref, token)
                val first = commits.optJSONObject(0)
                val newest = first?.optString("id").orEmpty()
                val oldId = previous.optString("head")
                if (alertCommits && newest.isNotBlank() && oldId.isNotBlank() && oldId != newest) {
                    alerts.add("${meta.name.substringAfter('/')} · 新提交 ${newest.take(7)}：${first?.optString("subject").orEmpty()}")
                }
                record.put("head", newest).put("commits", commits)
            } catch (e: Exception) {
                hints.add("提交：${readProblem(e)}；保留上次结果")
            }
            if (!stillActive()) return null
            try {
                val statuses = decode(previous.optJSONObject("outcomes")?.toString())
                val runs = readRuns(client, ref, token)
                for (run in runs) {
                    val id = run.workflow.toString()
                    if (shouldNotify(statuses.optString(id).takeIf { it.isNotBlank() }, run, previous.optBoolean("baseline"))) {
                        val summary = "${meta.name.substringAfter('/')} · ${run.title} #${run.number}：${stateLabel(run.state)}"
                        alerts.add(if (run.label.isBlank() || run.label == run.title) summary else "$summary\n${run.label}")
                    }
                    statuses.put(id, run.state)
                    if (run.state in failures) problems.put(JSONObject().put("name", "${run.title} #${run.number}")
                        .put("state", stateLabel(run.state)).put("id", run.sequence))
                }
                record.put("outcomes", statuses).put("baseline", true).put("problems", problems)
            } catch (e: Exception) { hints.add("Actions：${readProblem(e)}；保留上次结果") }
            if (hints.isNotEmpty()) errors++
            next.put(key, record)
            repoReports.put(JSONObject().put("repo", meta.name).put("commits", commits)
                .put("status", hints.joinToString("\n")).put("problems", record.optJSONArray("problems") ?: JSONArray()))
        }
        val summary = when {
            listError != null -> "仓库列表读取失败：$listError"
            rows.isEmpty() -> "没有可巡检的仓库"
            else -> "${rows.size} 个仓库 · ${alerts.size} 项新变化 · $errors 个读取异常" +
                if (capped > 0) " · 另有 $capped 个超出请求上限" else ""
        }
        return Scan(account, next, JSONObject().put("checkedAt", System.currentTimeMillis())
            .put("summary", summary).put("repositories", repoReports), alerts)
    }

    fun save(context: Context, scan: Scan) {
        if (owner(context) != scan.account) return
        val key = BulkRefreshPolicy.key(scan.account)
        prefs(context).edit().putString("state/$key", scan.state.toString())
            .putString("report/$key", scan.report.toString()).apply()
        if (scan.alerts.isNotEmpty()) postNotification(context, scan.alerts)
    }

    private fun postNotification(context: Context, alerts: List<String>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "仓库巡检",
            NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(OPEN_REPORT, true)
        val pending = PendingIntent.getActivity(context, NOTIFICATION, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val expanded = alerts.take(10).joinToString("\n\n") +
            if (alerts.size > 10) "\n\n另有 ${alerts.size - 10} 条，点开查看完整报告。" else ""
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("myplan · ${alerts.size} 项仓库变化")
            .setContentText(alerts.first().substringBefore('\n'))
            .setStyle(Notification.BigTextStyle().bigText(expanded))
            .setContentIntent(pending).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build())
    }
}

internal class RepoWatchJob : JobService() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private data class Task(val params: JobParameters, var future: Future<*>? = null)
    private val active = java.util.concurrent.ConcurrentHashMap<Int, Task>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == RepoWatch.PERIODIC && RepoWatch.minutes(this) == 0) return false
        val task = Task(params)
        active.put(params.jobId, task)?.future?.cancel(true)
        task.future = io.submit {
            fun running() = active[params.jobId] === task && !Thread.currentThread().isInterrupted
            val scan = runCatching { RepoWatch.read(applicationContext, ::running) }.getOrNull()
            main.post {
                if (active.remove(params.jobId, task)) {
                    try {
                        if (scan != null && (params.jobId != RepoWatch.PERIODIC || RepoWatch.minutes(this) > 0)) {
                            RepoWatch.save(applicationContext, scan)
                        }
                    }
                    finally { jobFinished(task.params, false) }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        active.remove(params.jobId)?.future?.cancel(true)
        return false
    }

    override fun onDestroy() {
        active.clear()
        io.shutdownNow()
        super.onDestroy()
    }
}
