package com.z2846852.mykit

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Uses the host's existing private-repository PAT without exposing data in any public repo. */
class GitHubFeatureUsageDiary(
    context: Context, private val token: String, private val mayWrite: () -> Boolean = { false }
) : FeatureUsageSync.PrivateDiary {
    private val appContext = context.applicationContext
    private val client = GitHubClient(appContext, FeatureUsageSync.REPO)
    private val branch: String
    private var contentsAuthorized = false

    init {
        require(token.isNotBlank()) { "请先配置可访问私有 My Diary 的 PAT" }
        branch = FeatureUsageSync.checkedBranch(client.repositoryInfo(token))
    }

    override fun read(app: FeatureUsageSync.App): FeatureUsageSync.File? {
        val ref = URLEncoder.encode(branch, "UTF-8")
        val result = try {
            client.getJson("/contents/${app.path}?ref=$ref", token, 760_000)
        } catch (e: GitHubClient.HttpError) {
            if (e.status != 404) throw e
            // Repository metadata can be visible even when a fine-grained PAT has no Contents.
            // A branch ref proves Contents read permission without opening any private source text.
            if (!contentsAuthorized) {
                val head = client.getJson("/git/ref/heads/$ref", token, 80_000)
                require(head.optString("ref") == "refs/heads/$branch") { "无法确认 My Diary 的读取权限" }
                contentsAuthorized = true
            }
            return null
        }
        require(result.optString("type") == "file" && result.optString("encoding") == "base64")
        require(result.optString("path") == app.path && result.getInt("size") in 1..FeatureUsageSync.MAX_BYTES)
        val sha = result.getString("sha")
        require(sha.matches(Regex("[0-9a-f]{40}")))
        val bytes = Base64.decode(result.getString("content"), Base64.DEFAULT)
        require(bytes.size in 1..FeatureUsageSync.MAX_BYTES)
        contentsAuthorized = true
        return FeatureUsageSync.File(sha, String(bytes, Charsets.UTF_8))
    }

    override fun compareAndSet(app: FeatureUsageSync.App, expectedSha: String?, content: String) {
        // A fresh visibility/branch check is required before every write, including CAS retry.
        require(mayWrite()) { "私有同步已关闭" }
        require(FeatureUsageSync.checkedBranch(client.repositoryInfo(token)) == branch) { "My Diary 默认分支已变化" }
        require(expectedSha == null || expectedSha.matches(Regex("[0-9a-f]{40}")))
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..FeatureUsageSync.MAX_BYTES)
        val payload = JSONObject().put("branch", branch).put("message", "更新 ${app.label} 功能使用日报")
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        if (expectedSha != null) payload.put("sha", expectedSha)
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        val connection = (URL(client.repositoryUrl + "/contents/" + app.path).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setFixedLengthStreamingMode(body.size)
            setRequestProperty("User-Agent", "MyKit/0.1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            require(mayWrite()) { "私有同步已关闭" }
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            GitHubRequestStats.record(appContext, "api", status)
            if (status == 409 || status == 422) {
                // GitHub returns 422 for one concurrent-create case. Only retry if base changed.
                if (read(app)?.sha != expectedSha) throw FeatureUsageSync.Conflict()
            }
            if (status != 200 && status != 201) throw IOException("My Diary 写入失败：HTTP $status")
            connection.inputStream.close()
        } finally { connection.disconnect() }
    }
}
