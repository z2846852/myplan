package com.z2846852.mykit

import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.util.Locale

/** Versioned cumulative daily counters; remote transport may only target the configured private Diary. */
object FeatureUsageSync {
    const val REPO = "z2846852/mydiary"
    const val MAX_BYTES = 400_000
    private const val MAX_INSTALLATIONS = 12
    private const val MAX_FEATURES = 64
    private const val MAX_COUNT = 1_000_000
    private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val installationPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    enum class App(val key: String, val label: String) {
        PLAN("myplan", "My Plan"), THINK("mythink", "My Think"),
        REPLAY("replay", "Replay"), WORK("mywork", "My Work"),
        BETTER_GAME("bettergame", "Better Game"), TABLE_GAME("tablegame", "Table Game");
        val path get() = "data/feature-usage/v1/$key.json"
    }

    data class File(val sha: String, val content: String)

    /** A transport verifies repository privacy and denies all writes for non-Diary targets. */
    interface PrivateDiary {
        fun read(app: App): File?
        @Throws(Conflict::class)
        fun compareAndSet(app: App, expectedSha: String?, content: String)
    }

    class Conflict : IOException("Another copy updated the usage counters")
    enum class WriteResult { NO_COMPLETED_DAYS, UNCHANGED, UPLOADED }

    private fun parseDay(key: String): LocalDate {
        require(datePattern.matches(key))
        return LocalDate.parse(key)
    }

    private fun counts(value: JSONObject): Map<String, Int> {
        require(value.length() <= MAX_FEATURES)
        return value.keys().asSequence().associate { key ->
            require(FeatureUsage.isKey(key))
            val count = value.get(key)
            require((count is Int || count is Long) && (count as Number).toLong() in 0L..MAX_COUNT.toLong())
            key to (count as Number).toInt()
        }.toSortedMap()
    }

    private fun objectDays(data: Map<LocalDate, Map<String, Int>>): JSONObject = JSONObject().apply {
        for ((day, dayCounts) in data.toSortedMap()) {
            put(day.toString(), JSONObject().apply { for ((key, value) in dayCounts.toSortedMap()) put(key, value) })
        }
    }

    internal fun decode(app: App, content: String): Map<String, Map<LocalDate, Map<String, Int>>> {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val root = JSONObject(content)
        require(root.opt("schema") == 1 && root.opt("app") == app.key && root.length() == 3)
        val installations = root.getJSONObject("installations")
        require(installations.length() <= MAX_INSTALLATIONS)
        return installations.keys().asSequence().associate { id ->
            require(installationPattern.matches(id))
            val dates = installations.getJSONObject(id)
            require(dates.length() <= FeatureUsage.RETAIN_DAYS + 3)
            id to dates.keys().asSequence().associate { day -> parseDay(day) to counts(dates.getJSONObject(day)) }.toSortedMap()
        }.toSortedMap()
    }

    internal fun encode(app: App, data: Map<String, Map<LocalDate, Map<String, Int>>>): String {
        require(data.size <= MAX_INSTALLATIONS) { "活跃安装记录超过 $MAX_INSTALLATIONS 个，已保留现有云端数据" }
        val out = JSONObject().put("schema", 1).put("app", app.key).put("installations", JSONObject().apply {
            for ((id, days) in data.toSortedMap()) {
                require(installationPattern.matches(id) && days.size <= FeatureUsage.RETAIN_DAYS + 3)
                for ((day, d) in days) {
                    require(datePattern.matches(day.toString()) && d.size <= MAX_FEATURES)
                    require(d.all { (key, count) -> FeatureUsage.isKey(key) && count in 0..MAX_COUNT })
                }
                put(id, objectDays(days))
            }
        }).toString() + "\n"
        require(out.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "云端统计超出容量，已保留现有数据" }
        return out
    }

    fun reconcile(
        diary: PrivateDiary,
        app: App,
        installation: String,
        local: Map<LocalDate, Map<String, Int>>,
        today: LocalDate
    ): WriteResult {
        require(installationPattern.matches(installation))
        val start = today.minusDays(FeatureUsage.RETAIN_DAYS - 1L)
        val completed = local.filterKeys { it >= start && it < today }
        if (completed.isEmpty()) return WriteResult.NO_COMPLETED_DAYS
        repeat(3) {
            val current = diary.read(app)
            val previous = current?.let { decode(app, it.content) }.orEmpty()
            // Retain other installations and merge cumulative values, never add retries.
            val next = previous.mapValues { (_, days) -> days.filterKeys { it >= start } }
                .filterValues { it.isNotEmpty() }.toMutableMap()
            val mine = next[installation].orEmpty().toMutableMap()
            for ((date, dayValues) in completed) {
                val combined = mine[date].orEmpty().toMutableMap()
                dayValues.forEach { (feature, n) ->
                    require(FeatureUsage.isKey(feature) && n in 0..MAX_COUNT)
                    combined[feature] = maxOf(combined[feature] ?: 0, n)
                }
                mine[date] = combined
            }
            next[installation] = mine
            if (next == previous) return WriteResult.UNCHANGED
            try {
                diary.compareAndSet(app, current?.sha, encode(app, next))
                return WriteResult.UPLOADED
            } catch (_: Conflict) { /* fetch latest and retry */ }
        }
        throw Conflict()
    }

    /** A present zero key is registered coverage; an absent date or feature key is not evidence. */
    fun readDayTotals(diary: PrivateDiary, app: App): Map<LocalDate, Map<String, Int>> {
        val file = diary.read(app) ?: return emptyMap()
        val aggregate = sortedMapOf<LocalDate, MutableMap<String, Int>>()
        for (install in decode(app, file.content).values) for ((day, counts) in install) {
            val combined = aggregate.getOrPut(day) { sortedMapOf() }
            for ((feature, n) in counts) combined[feature] = Math.addExact(combined[feature] ?: 0, n)
        }
        return aggregate.mapValues { it.value.toMap() }
    }

    internal fun checkedBranch(info: JSONObject): String {
        require(info.opt("private") == true &&
            info.optString("visibility") == "private" &&
            info.optString("full_name").lowercase(Locale.ROOT) == REPO) { "My Diary 必须是已核实的私有仓库" }
        val branch = info.getString("default_branch")
        require(branch.length in 1..200) { "未取得 My Diary 默认分支" }
        return branch
    }
}
