package com.z2846852.mydev

import android.app.Activity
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
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Screenshots may capture this public UI. Secret values are never rendered. */
class TodoSigningActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val clipboardOwner = UUID.randomUUID().toString()
    private lateinit var vault: TodoSigningVault
    private var signing: TodoSigningBundle? = null
    private val valueButtons = mutableListOf<Button>()
    private lateinit var generate: Button
    private lateinit var status: TextView
    private lateinit var fingerprint: TextView
    private var mayGenerate = false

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
        generate = button(body, "生成并保存") { create() }.apply { isEnabled = false }
        text(body, "GitHub Secrets · 新建两项", 17f, true)
        row(body, TodoSigningBundle.KEYSTORE_FIELD, true) { it.base64ForCopy() }
        row(body, TodoSigningBundle.PASSWORD_FIELD, true) { it.passwordForCopy() }
        button(body, "打开 GitHub Secrets") { githubSettings("secrets") }
        text(body, "GitHub Variables · 新建一项", 17f, true)
        row(body, TodoSigningBundle.FINGERPRINT_FIELD, false) { it.fingerprint() }
        fingerprint = text(body, "").apply {
            typeface = Typeface.MONOSPACE
            visibility = View.GONE
        }
        button(body, "打开 GitHub Variables") { githubSettings("variables") }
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
        valueButtons += slot("复制 Value", "复制 Value：$field") {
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
                result.fold({ existing ->
                    if (existing != null) showSaved(existing)
                    else {
                        status.text = "未生成签名"
                        mayGenerate = true
                        generate.isEnabled = true
                    }
                }, { status.text = "本机签名读取失败，未覆盖。" })
            }
        }
    }

    private fun create() {
        if (!mayGenerate) return
        mayGenerate = false
        status.text = "正在生成并保存…"
        generate.isEnabled = false
        worker.execute {
            val result = runCatching { vault.loadOrCreate() }
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    result.getOrNull()?.close()
                    return@runOnUiThread
                }
                result.fold(::showSaved, { status.text = "保存未确认，重开页面检查。" })
            }
        }
    }

    private fun showSaved(existing: TodoSigningBundle) {
        signing?.close()
        signing = existing
        generate.visibility = View.GONE
        status.text = "已加密保存在本机"
        fingerprint.text = existing.fingerprint()
        fingerprint.visibility = View.VISIBLE
        valueButtons.forEach { it.isEnabled = true }
    }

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

    private fun githubSettings(kind: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/z2846852/mytodo/settings/$kind/actions")))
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
