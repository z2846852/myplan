package com.z2846852.mydev

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.z2846852.mykit.FeatureUsage
import com.z2846852.mykit.FeatureUsageHost
import com.z2846852.mykit.FeatureUsageSync
import com.z2846852.mykit.FourQuadrantCalendar
import com.z2846852.mykit.GitHubFeatureUsageDiary
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.Executors

/** Count only explicitly registered, deliberate actions; never renders or automatic refreshes. */
internal object PlanUsage {
    enum class Event(private val id: String, val label: String, val color: String) : FeatureUsage.Feature {
        BOARD("open_board", "进入需求", "#6DABF6"),
        KIT("open_kit", "进入 Kit", "#F9B872"),
        WATCH("open_watch", "查看巡检", "#A3DFAA"),
        REFRESH_BOARD("refresh_board", "手动刷新需求", "#C9A5FA");
        override fun key() = id
    }

    private val remoteReader = Executors.newSingleThreadExecutor()
    private var instance: FeatureUsageHost<Event>? = null
    private val events = Event.values()
    private val appGroups = linkedMapOf(
        "常用工具" to listOf(FeatureUsageSync.App.PLAN, FeatureUsageSync.App.THINK,
            FeatureUsageSync.App.REPLAY, FeatureUsageSync.App.WORK),
        "游戏" to listOf(FeatureUsageSync.App.BETTER_GAME, FeatureUsageSync.App.TABLE_GAME)
    )
    private val apps = appGroups.values.flatten()
    private val shades = arrayOf("#6DABF6", "#F9B872", "#A3DFAA", "#C9A5FA")

    @Synchronized private fun host(context: Context): FeatureUsageHost<Event> =
        instance ?: FeatureUsageHost(context, Event::class.java, FeatureUsageSync.App.PLAN).also { instance = it }

    fun observed(context: Context, token: String) = host(context).onOpen(token)
    fun record(context: Context, event: Event) = host(context).record(event)

    private val labels = mapOf(
        FeatureUsageSync.App.PLAN to events.associate { it.key() to it.label },
        FeatureUsageSync.App.THINK to mapOf("diary" to "日记", "album" to "相册", "cognition" to "认知",
            "cognition_models" to "认知星图与模型", "welfare" to "福利星球", "cocoon" to "茧房",
            "finance" to "财务", "this_day" to "那年今日", "jots" to "碎碎念"),
        FeatureUsageSync.App.REPLAY to mapOf("open_360_course" to "360 高频词", "open_dictionary" to "词表与词典",
            "open_listening_practice" to "听力复述", "open_review" to "复习与专项",
            "open_video_learning" to "视频学习入口", "open_translation" to "中英互译"),
        FeatureUsageSync.App.WORK to mapOf("training_save" to "保存训练", "training_trends" to "训练趋势",
            "sleep_recording" to "开始睡眠录音", "sleep_trends" to "睡眠指标趋势",
            "voice_open" to "打开声音实验室", "phone_report_open" to "打开手机用量日报"),
        FeatureUsageSync.App.BETTER_GAME to mapOf("open_virus" to "病毒大作战", "open_offline_library" to "离线游戏库",
            "open_parking" to "停车场挑战", "open_ants" to "蚂蚁搬家", "open_sokoban" to "推箱子挑战",
            "open_1024" to "1024 合成球", "open_arcade" to "雷电弹幕", "open_maze" to "后室迷宫",
            "open_orbit" to "无垠宇宙"),
        FeatureUsageSync.App.TABLE_GAME to mapOf("create_room" to "创建房间", "join_room" to "加入房间",
            "start_match" to "开始游戏", "resume_room" to "恢复房间")
    )

    private class Remote(
        val days: Map<FeatureUsageSync.App, Map<LocalDate, Map<String, Int>>>,
        val failures: Set<FeatureUsageSync.App>
    )

    fun show(activity: Activity, token: String) {
        val usage = host(activity)
        val app = activity.applicationContext
        fun dp(n: Int) = (n * activity.resources.displayMetrics.density).toInt()
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }
        val mode = Button(activity).apply { text = "查看本机统计" }
        val group = Button(activity).apply { text = "常用工具 · 切换到游戏" }
        val status = TextView(activity).apply { text = "读取私有 My Diary…" }
        val details = TextView(activity).apply { textSize = 15f; setPadding(0, dp(8), 0, dp(8)) }
        val toggle = Button(activity).apply { isEnabled = false }
        val cloud = Button(activity).apply { isEnabled = false }
        val sync = Button(activity).apply { isEnabled = false }
        val erase = Button(activity).apply { text = "清除本机统计"; isEnabled = false }
        val chart = FourQuadrantCalendar(activity)
        val scroll = ScrollView(activity).apply { addView(panel) }
        listOf(mode, group, status).forEach { panel.addView(it) }
        panel.addView(chart, LinearLayout.LayoutParams(-1, dp(225)))
        listOf(details, toggle, cloud, sync, erase).forEach { panel.addView(it) }
        val dialog = AlertDialog.Builder(activity).setTitle("功能使用统计")
            .setView(scroll).setNegativeButton("关闭", null).create()

        var selected = LocalDate.now()
        var localMode = false
        var groupName = "常用工具"
        fun selectedApps() = appGroups.getValue(groupName)
        var generation = 0
        var current: FeatureUsageHost.State? = null
        var remote: Remote? = null

        fun showDetails() {
            if (localMode) {
                val values = current?.days?.get(selected)
                details.text = if (values == null) "$selected · 无记录（不等于没使用）"
                else events.joinToString("\n", prefix = "$selected · 本机记录\n") { e ->
                    "${e.label}　" + (values[e.key()]?.let { "$it 次" } ?: "未记录")
                }
                return
            }
            val data = remote
            details.text = if (data == null) "$selected · 尚未读取" else selectedApps().joinToString("\n\n", prefix = "$selected\n") { target ->
                val values = data.days[target]?.get(selected)
                when {
                    target in data.failures -> "${target.label} · 读取失败"
                    values == null -> "${target.label} · 无记录（不等于没使用）"
                    values.isEmpty() -> "${target.label} · 有日报，功能覆盖未知"
                    else -> buildString {
                        append("${target.label} · ${values.values.sum()} 次")
                        fun name(key: String) = labels[target]?.get(key) ?: key
                        values.entries.filter { it.value > 0 }.sortedByDescending { it.value }.forEach { (key, n) ->
                            append("\n  ${name(key)}  $n 次")
                        }
                        val unused = values.filterValues { it == 0 }.keys
                        if (unused.isNotEmpty()) append("\n  未使用：" + unused.joinToString("、", transform = ::name))
                    }
                }
            }
        }

        fun renderCalendar(data: Map<LocalDate, List<Int>>, names: List<Pair<String, String>>) {
            val categories = JSONArray()
            names.forEach { (name, color) -> categories.put(JSONObject().put("label", name).put("color", color)) }
            repeat(4 - names.size) { categories.put(JSONObject().put("reserved", true)) }
            val days = JSONArray()
            val today = LocalDate.now()
            val start = today.minusDays(365)
            data.forEach { (date, counts) ->
                if (date in start..today) days.put(JSONObject().put("day", date.toString()).put("counts", JSONArray(counts + List(4 - counts.size) { 0 })))
            }
            val help = "点日期看各项次数。无记录可能是未开启、未同步或没有打开 App，不代表没用。"
            val options = JSONObject().put("start", start.toString()).put("end", today.toString())
                .put("unit", " 次").put("allowEmpty", true).put("help", help)
            chart.setCalendar(if (localMode) "本机 My Plan" else "私有 My Diary", categories, days,
                intArrayOf(1, 3, 6), selected.toString(), true, options)
            showDetails()
        }

        fun renderLocal(state: FeatureUsageHost.State, note: String = "") {
            current = state
            val checked = state.lastChecked?.let { " · 最近检查 $it" }.orEmpty()
            status.text = listOf(
                if (state.enabled) "本机统计已开启 · 滚动保留 366 天" else "本机统计已关闭",
                if (state.syncEnabled) "私有同步开启 · 打开应用时至多每日同步一次$checked" else "私有同步已关闭",
                "只计这四个功能的点击次数；不上传内容或操作明细。",
                note
            ).filter { it.isNotBlank() }.joinToString("\n")
            toggle.text = if (state.enabled) "关闭本机统计" else "开启本机统计"
            toggle.isEnabled = true
            cloud.text = if (state.syncEnabled) "关闭私有同步" else "开启私有同步"
            cloud.isEnabled = state.enabled
            sync.text = "立即同步已结束的日期"
            sync.isEnabled = state.syncEnabled
            erase.isEnabled = state.days.isNotEmpty()
            renderCalendar(state.days.mapValues { (_, counts) -> events.map { counts[it.key()] ?: 0 } },
                events.map { it.label to it.color })
        }

        fun renderRemote(data: Remote, focusLatest: Boolean = false) {
            remote = data
            val visible = selectedApps()
            val failed = visible.filter { it in data.failures }
            status.text = when {
                failed.isNotEmpty() -> "部分应用读取失败：${failed.joinToString("、") { it.label }}"
                visible.all { data.days[it].isNullOrEmpty() } -> "暂无上传的日报。各 App 开启私有同步后，才会在这里出现。"
                else -> "各 App 已上传的日报 · 不含今天尚未结束的统计日"
            }
            val allDates = visible.flatMap { data.days[it]?.keys.orEmpty() }.toSet()
            val values = allDates.associateWith { day -> visible.map { target -> data.days[target]?.get(day)?.values?.sum() ?: 0 } }
            if (focusLatest && selected !in allDates) {
                val latest = allDates.filterNot { it.isAfter(LocalDate.now()) }.maxOrNull()
                if (latest != null) selected = latest
            }
            renderCalendar(values, visible.mapIndexed { i, target -> target.label to shades[i] })
        }

        fun alive(serial: Int) = !activity.isDestroyed && dialog.isShowing && generation == serial

        fun localRequest(request: (((Result<FeatureUsageHost.State>) -> Unit)) -> Unit) {
            val serial = ++generation
            listOf(toggle, cloud, sync, erase).forEach { it.isEnabled = false }
            request { result ->
                activity.runOnUiThread {
                    if (alive(serial)) result.fold({ renderLocal(it) }, {
                        status.text = it.message ?: "本机操作失败"
                        toggle.text = "重试"
                        toggle.isEnabled = true
                        current = null
                    })
                }
            }
        }

        fun refreshRemote() {
            val serial = ++generation
            if (token.isBlank()) {
                status.text = "未配置 PAT，无法查看私有 My Diary。也可单独查看本机统计。"
                return
            }
            status.text = "读取私有 My Diary…"
            sync.isEnabled = false
            remoteReader.execute {
                val result = runCatching {
                    val diary = GitHubFeatureUsageDiary(app, token)
                    val captures = apps.associateWith { target -> runCatching { FeatureUsageSync.readDayTotals(diary, target) } }
                    Remote(captures.mapNotNull { (key, value) -> value.getOrNull()?.let { key to it } }.toMap(),
                        captures.filterValues { it.isFailure }.keys)
                }
                activity.runOnUiThread {
                    if (alive(serial)) {
                        sync.isEnabled = true
                        result.fold({ renderRemote(it, true) }) { status.text = it.message ?: "未能读取私有 My Diary" }
                    }
                }
            }
        }

        fun switchMode(local: Boolean) {
            localMode = local
            selected = if (local) LocalDate.now() else LocalDate.now().minusDays(1)
            mode.text = if (local) "查看各 App 已同步统计" else "查看本机统计"
            group.visibility = if (local) android.view.View.GONE else android.view.View.VISIBLE
            listOf(toggle, cloud, erase).forEach { it.visibility = if (local) android.view.View.VISIBLE else android.view.View.GONE }
            sync.text = if (local) "立即同步已结束的日期" else "刷新私有统计"
            sync.isEnabled = if (local) current?.syncEnabled == true else token.isNotBlank()
            if (local) localRequest(usage::snapshot) else refreshRemote()
        }

        mode.setOnClickListener { switchMode(!localMode) }
        group.setOnClickListener {
            groupName = if (groupName == "常用工具") "游戏" else "常用工具"
            group.text = if (groupName == "常用工具") "常用工具 · 切换到游戏" else "游戏 · 切换到常用工具"
            remote?.let { renderRemote(it) }
        }
        chart.onDaySelected = { day ->
            runCatching { LocalDate.parse(day) }.getOrNull()?.let {
                selected = it
                chart.selectDay(day)
                showDetails()
            }
        }
        toggle.setOnClickListener {
            val old = current
            if (old == null) localRequest(usage::snapshot)
            else localRequest { done -> usage.setCollection(!old.enabled, done) }
        }
        cloud.setOnClickListener {
            val old = current ?: return@setOnClickListener
            if (!old.syncEnabled && token.isBlank()) {
                status.text = "请先配置可写入私有 My Diary 的 PAT。"
            } else localRequest { done -> usage.setCloudSync(!old.syncEnabled, done) }
        }
        sync.setOnClickListener {
            if (!localMode) { refreshRemote(); return@setOnClickListener }
            val serial = ++generation
            sync.isEnabled = false
            status.text = "同步中…"
            usage.syncNow(token) { result ->
                activity.runOnUiThread {
                    if (alive(serial)) result.fold({ (state, outcome) ->
                        val note = when (outcome) {
                            FeatureUsageSync.WriteResult.UPLOADED -> "已上传日报"
                            FeatureUsageSync.WriteResult.UNCHANGED -> "私有日报已是最新"
                            FeatureUsageSync.WriteResult.NO_COMPLETED_DAYS -> "还没有已结束的统计日"
                        }
                        renderLocal(state, note)
                    }, {
                        status.text = it.message ?: "同步失败"
                        sync.isEnabled = true
                    })
                }
            }
        }
        erase.setOnClickListener {
            AlertDialog.Builder(activity).setTitle("清除本机统计？")
                .setMessage("只清除本机次数；不清除已上传到私有 My Diary 的统计和 Git 历史。")
                .setNegativeButton("取消", null).setPositiveButton("清除") { _, _ ->
                    localRequest(usage::clearLocal)
                }.show()
        }
        dialog.setOnDismissListener {
            chart.onDaySelected = null
            panel.removeView(chart)
            chart.destroy()
        }
        dialog.show()
        switchMode(false)
    }
}
