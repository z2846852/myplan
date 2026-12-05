package com.z2846852.mykit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/** Shared MyWork calendar; only date/category counts are supplied, never media or credentials. */
@SuppressLint("SetJavaScriptEnabled")
class FourQuadrantCalendar(context: Context) : WebView(context) {
    var onDaySelected: ((String) -> Unit)? = null
    var onRangeSelected: ((Int) -> Unit)? = null
    var onCategorySelected: ((Int) -> Unit)? = null
    private var ready = false
    private var pending: String? = null
    private var selectionJs: String = "null"
    init {
        setBackgroundColor(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.domStorageEnabled = false
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                pending?.let { render(it) }
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame) handle(request.url)
                return true
            }
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                handle(Uri.parse(url))
                return true
            }
        }
        fun asset(name: String) = context.assets.open("mykit/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val html = asset("four-quadrant-calendar.html").replace("<!-- MYKIT_CONTRIBUTION -->",
            "<script>" + asset("contribution-calendar.js") + "</script>")
        loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }
    private fun handle(uri: Uri) {
        if (uri.scheme != "mykit-calendar" || uri.pathSegments.size != 1) return
        val key = uri.lastPathSegment ?: return
        when (uri.host) {
            "day" -> if (key == "unknown" || Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(key)) onDaySelected?.invoke(key)
            "range" -> key.toIntOrNull()?.takeIf { it >= 0 }?.let { onRangeSelected?.invoke(it) }
            "category" -> key.toIntOrNull()?.takeIf { it in 0..3 }?.let { onCategorySelected?.invoke(it) }
        }
    }
    private fun render(value: String) {
        evaluateJavascript("renderCalendar(JSON.parse(" + JSONObject.quote(value) + "));select($selectionJs)", null)
    }
    fun setCalendar(title: String, categories: JSONArray, days: JSONArray, thresholds: IntArray,
                    selected: String? = null, focusLatest: Boolean = false,
                    options: JSONObject = JSONObject()) {
        require(categories.length() == 4 && thresholds.size == 3)
        val value = JSONObject(options.toString()).put("title",title).put("categories",categories).put("days",days)
            .put("thresholds",JSONArray(thresholds.toList())).put("selected",selected ?: JSONObject.NULL)
            .put("focusLatest",focusLatest).toString()
        selectionJs = selected?.let { JSONObject.quote(it) } ?: "null"
        pending = value
        if (ready) render(value)
    }
    fun selectDay(day: String?) {
        selectionJs = day?.let { JSONObject.quote(it) } ?: "null"
        if (ready) evaluateJavascript("select($selectionJs)", null)
    }
}
