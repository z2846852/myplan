package com.z2846852.mydev

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.z2846852.mykit.SecureStore
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Screenshots may capture this public UI. Secret values are never rendered. */
class TodoSigningActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val clipboardOwner = UUID.randomUUID().toString()
    private lateinit var vault: TodoSigningVault
    private var signing: TodoSigningBundle? = null
    private val valueButtons = mutableMapOf<String, Button>()
    private lateinit var generate: Button
    private lateinit var status: TextView
    private lateinit var fingerprint: TextView
    private var oneTap: Button? = null
    private lateinit var offlineFallback: Button
    private lateinit var recoveryCopy: Button
    private var busy = true
    private var loaded = false
    private var knownRemoteConflict = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "My Todo 签名生成器"
        vault = TodoSigningVault(applicationContext)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isSaveEnabled = false
            addView(body)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() or
                            android.view.WindowInsets.Type.displayCutout(),
                    )
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                }
                insets
            }
        }
        setContentView(scroll)

        text(body, "My Todo 签名生成器", 22f, true)
        status = text(body, "正在读取本机签名…").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        generate = button(body, if (BuildConfig.TODO_SIGNING_V2_ENABLED) "检查并准备手动配置" else "检查并准备签名") {
            checkAndPrepare()
        }.apply { isEnabled = false }
        if (BuildConfig.TODO_SIGNING_V2_ENABLED) {
            oneTap = button(body, "一键配置 My Todo 签名") { provisionOnline() }.apply { isEnabled = false }
            text(body, "首次使用：仅为 My Todo 加密上传本机签名并登记证书。不覆盖旧签名、不触发发布。")
        }
        offlineFallback = button(body, "已在 GitHub 核对，离线准备") {
            confirmOfflinePreparation()
        }.apply { visibility = View.GONE }
        recoveryCopy = button(body, "备份本机签名") { openRecoveryCopy() }.apply {
            visibility = View.GONE
        }
        text(body, "只检查 z2846852/mytodo。首次生成后会加密保存到本机；不会自动上传、替换签名或发布。")
        text(body, "GitHub Secrets · 只新建缺项", 17f, true)
        row(body, TodoSigningBundle.KEYSTORE_FIELD, true) { it.base64ForCopy() }
        row(body, TodoSigningBundle.PASSWORD_FIELD, true) { it.passwordForCopy() }
        button(body, "打开 GitHub Secrets") { githubSettings("secrets") }
        text(body, "GitHub Variables · 只新建缺项", 17f, true)
        row(body, TodoSigningBundle.FINGERPRINT_FIELD, false) { it.fingerprint() }
        fingerprint = text(body, "").apply {
            typeface = Typeface.MONOSPACE
            visibility = View.GONE
        }
        button(body, "打开 GitHub Variables") { githubSettings("variables") }
        button(body, "查看 My Todo 发布记录") { openGitHubPage("/releases") }
        text(body, "只点 GitHub 的 New，不要编辑已存在的同名项。保存后可返回复查；正式包是否签对，以发布构建核验为准。")
        button(body, "清除本工具的剪贴板") { clearOwnClipboard() }
        load()
    }

    private fun row(parent: LinearLayout, field: String, sensitive: Boolean, value: (TodoSigningBundle) -> String) {
        text(parent, field, 14f, true)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(buttons)
        fun slot(title: String, description: String, click: () -> Unit): Button =
            Button(this).apply {
                text = title
                contentDescription = description
                isAllCaps = false
                minimumHeight = dp(48)
                setOnClickListener { click() }
                buttons.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
            }
        slot("复制 Name", "复制 Name：$field") { copy("Name", field, false) }
        valueButtons[field] = slot("复制 Value", "复制 Value：$field") {
            signing?.let { copy("Value", value(it), sensitive) }
        }.apply { isEnabled = false }
    }

    private fun load() {
        worker.execute {
            val result = runCatching { vault.load() }
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    result.getOrNull()?.close()
                    return@runOnUiThread
                }
                busy = false
                result.fold({ existing ->
                    loaded = true
                    generate.isEnabled = true
                    oneTap?.isEnabled = true
                    existing?.let(::showSaved)
                    status.text = if (existing != null) "已加密保存在本机；可以检查 GitHub。"
                        else "未生成签名。先检查该仓库是否已配置或发布。"
                }, { status.text = "本机签名读取失败；没有覆盖，请保留原记录。" })
            }
        }
    }

    private fun checkAndPrepare() {
        if (!loaded || busy) return
        busy = true
        generate.isEnabled = false
        oneTap?.isEnabled = false
        offlineFallback.visibility = View.GONE
        allowCopies()
        val localPin = signing?.fingerprint()
        status.text = "正在检查 GitHub 配置和发布记录…"
        worker.execute {
            // Read the token only for this explicit check. It is never put in an intent,
            // saved state or additional store, and the helper only sends it to api.github.com.
            val token = runCatching {
                SecureStore(applicationContext, "dev_vault", "dev_token_v1").read("pat")
            }.getOrNull()
            val report = TodoSigningReadiness.lookUp(token, localPin)
            val created = if (report.mayStart() && localPin == null) {
                runCatching { vault.loadOrCreate() }
            } else null
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    created?.getOrNull()?.close()
                    return@runOnUiThread
                }
                busy = false
                generate.isEnabled = true
                oneTap?.isEnabled = true
                if (created?.isFailure == true) {
                    status.text = "仓库没有发现已有签名配置，但本机保存未确认；可重开检查。"
                    return@runOnUiThread
                }
                created?.getOrNull()?.let(::showSaved)
                showReadiness(report)
            }
        }
    }

    private fun provisionOnline() {
        if (!BuildConfig.TODO_SIGNING_V2_ENABLED || !loaded || busy) return
        busy = true
        generate.isEnabled = false
        oneTap?.isEnabled = false
        offlineFallback.visibility = View.GONE
        allowCopies()
        status.text = "核对 My Todo 签名，已有签名不会替换…"
        worker.execute {
            val online = runCatching {
                val token = SecureStore(applicationContext, "dev_vault", "dev_token_v1").read("pat")
                if (!TodoSigningGitHub.usableToken(token)) TodoSigningProvisioning.Status.AUTH_REQUIRED
                else TodoSigningProvisioning.run(
                    TodoSigningGitHub(token), TodoSigningLocalProvisioning(applicationContext),
                    TodoSigningGitHub::sealedBox,
                )
            }.getOrDefault(TodoSigningProvisioning.Status.UNAVAILABLE)
            val saved = runCatching { vault.load() }.getOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    saved?.close()
                    return@runOnUiThread
                }
                busy = false
                generate.isEnabled = true
                oneTap?.isEnabled = true
                saved?.let(::showSaved)
                knownRemoteConflict = knownRemoteConflict || when (online) {
                    TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED,
                    TodoSigningProvisioning.Status.LEGACY_CONFIG_EXISTS,
                    TodoSigningProvisioning.Status.PUBLISHED,
                    TodoSigningProvisioning.Status.CONFLICT,
                    TodoSigningProvisioning.Status.PUT_COLLISION,
                    TodoSigningProvisioning.Status.PUT_UNKNOWN,
                    TodoSigningProvisioning.Status.ACTIVATION_PENDING,
                    TodoSigningProvisioning.Status.ACTIVATION_AUTH_REQUIRED -> true
                    else -> false
                }
                status.text = when (online) {
                    TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED ->
                        "GitHub 已登记同一张证书的签名；密钥本身不可读，正式发布还须构建验签。"
                    TodoSigningProvisioning.Status.LEGACY_CONFIG_EXISTS ->
                        "仓库已有旧版签名配置，未更改。用 GitHub 核对原配置。"
                    TodoSigningProvisioning.Status.PUBLISHED ->
                        "已有发布，不能新建签名。请使用原签名。"
                    TodoSigningProvisioning.Status.CONFLICT ->
                        "检测到签名冲突，未激活新签名。请保留当前配置。"
                    TodoSigningProvisioning.Status.PUT_COLLISION ->
                        "GitHub 报告此签名项不是新建，已停止登记；现行签名未切换。"
                    TodoSigningProvisioning.Status.AUTH_REQUIRED ->
                        "现有凭据不能配置此仓库。可仅为 My Todo 授权 Secrets 和 Variables 读写后重试，或留用原签名。"
                    TodoSigningProvisioning.Status.SEALING_UNAVAILABLE ->
                        "本机加密不可用。没有上传签名，请不要改已有配置。"
                    TodoSigningProvisioning.Status.PUT_UNKNOWN ->
                        "无法确认上传，没有激活。重试会使用新的签名项名称，不重写上次的项。"
                    TodoSigningProvisioning.Status.ACTIVATION_PENDING ->
                        "未确认登记完成。可重试；如果已保存上传回执，不重传签名。"
                    TodoSigningProvisioning.Status.ACTIVATION_AUTH_REQUIRED ->
                        "签名已临时存入 GitHub，但未启用。请只授权该仓库的 Variables 写入，再重试登记。"
                    TodoSigningProvisioning.Status.WORKFLOW_NOT_READY ->
                        "My Todo 主分支还没启用新版签名流程；没有切换现有签名。"
                    TodoSigningProvisioning.Status.UNAVAILABLE ->
                        "未能核对签名状态。可重试；不会盲目覆盖或重新发布。"
                }
            }
        }
    }

    private fun showReadiness(report: TodoSigningReadiness.Result) {
        knownRemoteConflict = knownRemoteConflict || report.anyRelease() ||
            report.keystorePresent() || report.passwordPresent() || report.pinPresent() || report.activeV2Present()
        when (report.state()) {
            TodoSigningReadiness.State.MATCHES_LOCAL_PIN -> {
                status.text = "两项 Secret 已登记，公开指纹与本机一致。密钥内容不可读，正式发布须通过构建验签。"
            }
            TodoSigningReadiness.State.PARTIAL_MATCHING_PIN -> {
                if (!report.anyRelease()) {
                    allowCopies(*listOfNotNull(
                        TodoSigningBundle.KEYSTORE_FIELD.takeUnless { report.keystorePresent() },
                        TodoSigningBundle.PASSWORD_FIELD.takeUnless { report.passwordPresent() },
                    ).toTypedArray())
                    status.text = "公开指纹与本机一致。只补标出的缺项，不改已有 Secret；保存后回来复查。"
                } else {
                    knownRemoteConflict = true
                    status.text = "已有发布，签名项不全。请找回原配置，不要重新生成或替换。"
                }
            }
            TodoSigningReadiness.State.EMPTY -> {
                if (report.mayStart() && signing != null) {
                    allowAllCopies()
                    status.text = "本机已加密保存。GitHub 暂未发现签名项；请只新建两项 Secret 和一项公开指纹。"
                } else {
                    knownRemoteConflict = true
                    status.text = "仓库已有发布。保留原签名，不生成或替换。"
                }
            }
            TodoSigningReadiness.State.PARTIAL_UNVERIFIED -> {
                knownRemoteConflict = true
                status.text = "GitHub 已有签名项，但无法确认归属。未生成、未写入；请核对原签名，不覆盖。"
            }
            TodoSigningReadiness.State.PIN_MISMATCH -> {
                knownRemoteConflict = true
                status.text = "GitHub 的公开指纹无效或与本机不同。请保留原签名，不要覆盖。"
            }
            TodoSigningReadiness.State.WRONG_REPOSITORY -> {
                knownRemoteConflict = true
                status.text = "无法确认仓库是原来的 My Todo；本机和 GitHub 均未改动。"
            }
            TodoSigningReadiness.State.ACTIVE_V2_EXISTS -> {
                knownRemoteConflict = true
                status.text = "GitHub 已有新版签名配置，不应再新建旧版 Secret。" +
                    if (BuildConfig.TODO_SIGNING_V2_ENABLED) "可用一键配置按钮核对本机身份。" else ""
            }
            TodoSigningReadiness.State.NO_CREDENTIAL,
            TodoSigningReadiness.State.UNAUTHORIZED,
            TodoSigningReadiness.State.UNAVAILABLE -> {
                status.text = when (report.state()) {
                    TodoSigningReadiness.State.NO_CREDENTIAL -> "My Plan 未找到现有 GitHub 凭据。"
                    TodoSigningReadiness.State.UNAUTHORIZED -> "当前凭据无权核对 GitHub 签名项，或请求受限。"
                    else -> "暂未能核对 GitHub 签名，不能当作空仓库。"
                } + "请在下方打开 GitHub Settings 核对；没有做任何更改。"
                if (!knownRemoteConflict) offlineFallback.visibility = View.VISIBLE
            }
        }
    }

    private fun confirmOfflinePreparation() {
        if (!loaded || busy || knownRemoteConflict) return
        AlertDialog.Builder(this)
            .setTitle("刚确认 GitHub 尚未配置？")
            .setMessage("请只在 GitHub 中确认 My Todo 从未发布，而且两项旧版签名 Secret、公开指纹和 MYTODO_SIGNING_SLOT_V2 都不存在时继续。这里只在本机准备，不向 GitHub 写入。")
            .setNegativeButton("返回核对", null)
            .setPositiveButton("均不存在，准备本机签名") { _, _ -> offlinePrepare() }
            .show()
    }

    private fun offlinePrepare() {
        if (!loaded || busy || knownRemoteConflict) return
        if (signing != null) {
            allowAllCopies()
            status.text = "复用本机已保存的签名；只在 GitHub 新建，不编辑已有项。"
            return
        }
        busy = true
        generate.isEnabled = false
        oneTap?.isEnabled = false
        offlineFallback.visibility = View.GONE
        status.text = "正在本机生成并加密保存…"
        worker.execute {
            val result = runCatching { vault.loadOrCreate() }
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    result.getOrNull()?.close()
                    return@runOnUiThread
                }
                busy = false
                generate.isEnabled = true
                oneTap?.isEnabled = true
                result.fold({ existing ->
                    showSaved(existing)
                    allowAllCopies()
                    status.text = "本机已加密保存。请只在 GitHub 新建，不编辑已有项。"
                }, { status.text = "保存未确认；请重开页面检查本机签名。" })
            }
        }
    }

    private fun openRecoveryCopy() {
        val existing = signing ?: return
        AlertDialog.Builder(this)
            .setTitle("复制到你自己的加密密码管理器")
            .setItems(arrayOf("复制签名库 Base64", "复制签名库密码", "复制公开证书指纹")) { _, entry ->
                when (entry) {
                    0 -> copy("签名库 Base64", existing.base64ForCopy(), true)
                    1 -> copy("签名库密码", existing.passwordForCopy(), true)
                    2 -> copy("公开证书指纹", existing.fingerprint(), false)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSaved(existing: TodoSigningBundle) {
        signing?.close()
        signing = existing
        generate.text = "重新检查 GitHub"
        fingerprint.text = existing.fingerprint()
        fingerprint.visibility = View.VISIBLE
        recoveryCopy.visibility = View.VISIBLE
    }

    private fun allowCopies(vararg fields: String) {
        valueButtons.forEach { (field, button) -> button.isEnabled = signing != null && field in fields }
    }

    private fun allowAllCopies() = allowCopies(
        TodoSigningBundle.KEYSTORE_FIELD, TodoSigningBundle.PASSWORD_FIELD, TodoSigningBundle.FINGERPRINT_FIELD,
    )

    private fun copy(label: String, text: String, sensitive: Boolean) {
        val ok = runCatching {
            val clip = ClipData.newPlainText(label, text)
            clip.description.extras = PersistableBundle().apply {
                putString(CLIP_OWNER, clipboardOwner)
                if (sensitive) putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }.isSuccess
        Toast.makeText(this, if (ok) "已复制 $label" else "未能复制，请重试", Toast.LENGTH_SHORT).show()
    }

    private fun clearOwnClipboard() {
        val cleared = runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java)
            if (clipboard.primaryClipDescription?.extras?.getString(CLIP_OWNER) != clipboardOwner) {
                return@runCatching false
            }
            if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
            else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            true
        }.getOrDefault(false)
        Toast.makeText(this, if (cleared) "剪贴板已清除" else "未改动剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun githubSettings(kind: String) = openGitHubPage("/settings/$kind/actions")

    private fun openGitHubPage(path: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/z2846852/mytodo$path")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "找不到浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        signing?.close()
        signing = null
        // Let a requested atomic save finish if the device rotates mid-generation.
        worker.shutdown()
        super.onDestroy()
    }

    private fun text(target: LinearLayout, content: String, size: Float = 15f, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = content
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3), 0, dp(3))
            target.addView(this)
        }

    private fun button(target: LinearLayout, label: String, click: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            minimumHeight = dp(48)
            setOnClickListener { click() }
            target.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()

    private companion object {
        const val CLIP_OWNER = "com.z2846852.mydev.TODO_SIGNING_CLIP_OWNER"
    }
}
