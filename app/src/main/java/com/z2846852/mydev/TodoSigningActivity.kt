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
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** No exports, files, logs, intents or saved instance state carry these credentials. */
class TodoSigningActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val clipboardOwner = UUID.randomUUID().toString()
    private var bundle: TodoSigningBundle? = null
    private var generating = false
    private lateinit var generateButton: Button
    private lateinit var status: TextView
    private lateinit var fingerprint: TextView
    private lateinit var values: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        title = "My Todo 签名生成器"
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(20))
            // Keep the view tree out of Bundle and the Autofill service.
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isSaveEnabled = false
            addView(body)
            // My Plan targets API 35; keep the tool clear of gesture/status bars.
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
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { requestExit() }
        }

        text(body, "My Todo 签名生成器", 23f, true)
        text(body, "只用于 My Todo 首次正式签名，别用于替换已经发布版本的密钥。仅在手机本地生成，不联网、不写文件，也不自动上传。")
        generateButton = button(body, "生成首套 My Todo 签名") { confirmGeneration() }
        status = text(body, "尚未生成").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        values = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        body.addView(values)
        text(values, "1 · 保存恢复副本", 18f, true)
        text(values, "把 Base64 和对应密码分别复制到可信密码管理器的加密备注。关闭页面、旋转屏幕或系统回收进程可能丢失结果；GitHub Secrets 设置后也看不回。不要发给任何人或粘贴到聊天。")
        text(values, "2 · 在 GitHub 添加两个 Secrets", 18f, true)
        text(values, "打开下方的 My Todo Actions Secrets。点 New repository secret，把字段名填到 Name，复制的值贴到 Secret，再点 Add secret。两项分别建。")
        text(values, TodoSigningBundle.KEYSTORE_FIELD, bold = true)
        button(values, "复制签名库 Base64") {
            bundle?.let { copy(TodoSigningBundle.KEYSTORE_FIELD, it.base64ForCopy(), true) }
        }
        text(values, TodoSigningBundle.PASSWORD_FIELD, bold = true)
        text(values, "这是签名库密码，不是 GitHub 密码或 PAT。")
        button(values, "复制签名库密码") {
            bundle?.let { copy(TodoSigningBundle.PASSWORD_FIELD, it.passwordForCopy(), true) }
        }
        button(values, "打开 My Todo Actions Secrets") { githubSettings("secrets") }
        text(values, "3 · 在 GitHub 添加公开指纹", 18f, true)
        text(values, "打开下方的 My Todo Actions Variables。点 New repository variable，把字段名填到 Name、指纹贴到 Value，再点 Add variable。")
        text(values, TodoSigningBundle.FINGERPRINT_FIELD, bold = true)
        fingerprint = text(values, "").apply { typeface = Typeface.MONOSPACE }
        button(values, "复制公开 SHA-256 指纹") {
            bundle?.let { copy(TodoSigningBundle.FINGERPRINT_FIELD, it.fingerprint(), false) }
        }
        button(values, "打开 My Todo Actions Variables") { githubSettings("variables") }
        text(values, "每次复制前确认要粘贴到哪。系统仅隐藏敏感预览；输入法或设备间剪贴板同步仍可能读取内容，建议先关闭剪贴板同步。")
        button(values, "清除本工具的剪贴板内容") { clearOwnClipboard() }
        button(body, "关闭生成器") { requestExit() }
    }

    private fun confirmGeneration() {
        if (generating || bundle != null) return
        AlertDialog.Builder(this)
            .setTitle("生成新的 My Todo 签名？")
            .setMessage("只在从未给 My Todo 配置正式签名时继续。已经配置过就使用原来的签名，不要重新生成。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认生成") { _, _ -> generate() }
            .show()
    }

    private fun generate() {
        if (generating || bundle != null) return
        generating = true
        generateButton.isEnabled = false
        values.visibility = View.GONE
        status.text = "正在本机生成签名…"
        worker.execute {
            val ready = runCatching { TodoSigningBundle.generate() }.getOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    ready?.close()
                    return@runOnUiThread
                }
                generating = false
                generateButton.isEnabled = true
                if (ready == null) {
                    status.text = "未能生成，未写入任何数据。可重试。"
                } else {
                    bundle = ready
                    generateButton.visibility = View.GONE
                    status.text = "生成完成。请先保存恢复副本，再配置 GitHub。"
                }
                bundle?.let {
                    fingerprint.text = it.fingerprint()
                    values.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun copy(label: String, text: String, sensitive: Boolean) {
        val ok = runCatching {
            val clip = ClipData.newPlainText(label, text)
            clip.description.extras = PersistableBundle().apply {
                putString(CLIP_OWNER, clipboardOwner)
                // Literal is the Android-documented compatibility key for Android < 33.
                if (sensitive) putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }.isSuccess
        Toast.makeText(this, if (ok) "已复制：$label" else "未能复制，请重试", Toast.LENGTH_SHORT).show()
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
        Toast.makeText(this, if (cleared) "已清除本工具的剪贴板内容" else "未改动剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun githubSettings(kind: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/z2846852/mytodo/settings/$kind/actions")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "找不到浏览器，请打开 GitHub 的 My Todo 仓库设置", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() = requestExit()

    private fun requestExit() {
        if (isFinishing) return
        if (bundle == null && !generating) {
            finish()
            return
        }
        AlertDialog.Builder(this).setTitle("关闭签名生成器？")
            .setMessage("页面关闭后无法找回本次结果。离开前请在密码管理器保存 Base64 和对应密码。关闭不会清空系统剪贴板。")
            .setNegativeButton("继续留在这里", null)
            .setPositiveButton("关闭并清除页面内容") { _, _ -> finish() }
            .show()
    }

    override fun onDestroy() {
        bundle?.close()
        bundle = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun text(target: LinearLayout, content: String, size: Float = 15f, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = content
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(6))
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
