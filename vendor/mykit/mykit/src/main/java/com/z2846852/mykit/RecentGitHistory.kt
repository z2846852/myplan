package com.z2846852.mykit

import android.content.Context
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** On-demand, read-only Git history. Hosts verify their own private repository identity first. */
class RecentGitHistory(context: Context, repository: String, private val token: String) {
    private val client = GitHubClient(context, repository)
    data class Commit(val sha: String, val message: String, val author: String, val date: String,
                      val parents: List<String>)
    data class File(val name: String, val previous: String, val status: String, val additions: Int,
                    val deletions: Int, val bytes: Long?)
    data class Detail(val sha: String, val parent: String?, val files: List<File>, val capped: Boolean)

    private fun rows(array: JSONArray?) = array?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
    private fun checkedSha(value: String) = value.also { require(it.matches(Regex("[0-9a-f]{40}"))) }
    private fun parents(commit: JSONObject) = rows(commit.optJSONArray("parents")).map { checkedSha(it.getString("sha")) }
    private fun treeOf(commit: JSONObject?) = commit?.optJSONObject("tree")?.optString("sha").orEmpty()
    private fun encoded(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun recent(ref: String? = null, page: Int = 1): List<Commit> {
        val branch = ref ?: client.repositoryInfo(token).getString("default_branch")
        return rows(client.recentCommits(branch, token, page)).take(10).map { row ->
            val data = row.getJSONObject("commit")
            val author = data.optJSONObject("author")
            Commit(checkedSha(row.getString("sha")), data.optString("message"), author?.optString("name").orEmpty(),
                author?.optString("date").orEmpty(), parents(row))
        }
    }

    fun detail(sha: String): Detail {
        val id = checkedSha(sha)
        val files = mutableListOf<JSONObject>()
        var firstParent: String? = null
        var afterTree = ""
        var capped = true
        for (page in 1..30) {
            val row = client.getJson("/commits/"+encoded(id)+"?per_page=100&page="+page, token, 16_000_000)
            check(row.getString("sha") == id) { "Git 提交 SHA 不一致" }
            if (page == 1) {
                firstParent = parents(row).firstOrNull()
                afterTree = treeOf(row.optJSONObject("commit"))
            }
            val batch = rows(row.getJSONArray("files"))
            files.addAll(batch)
            if (batch.size < 100) {
                capped = false
                break
            }
        }
        val treeSizes = mutableMapOf<String, Map<String, Long>>()
        fun sizes(tree: String): Map<String, Long> {
            if (tree.isEmpty()) return emptyMap()
            return treeSizes.getOrPut(tree) {
                runCatching { client.treeBlobSizes(tree, token).bytesByPath }.getOrDefault(emptyMap())
            }
        }
        val current = if (files.any { it.optString("status") != "removed" }) sizes(afterTree) else emptyMap()
        val previous = if (firstParent != null && files.any { it.optString("status") == "removed" }) {
            val parent = firstParent
            val tree = runCatching {
                val data = client.getJson("/git/commits/"+parent, token)
                check(data.getString("sha") == parent)
                treeOf(data)
            }.getOrDefault("")
            sizes(tree)
        } else emptyMap()
        return Detail(id, firstParent, files.map {
            val status = it.getString("status")
            val name = it.getString("filename")
            File(name, it.optString("previous_filename"), status, it.optInt("additions"), it.optInt("deletions"),
                (if (status == "removed") previous else current)[name])
        }, capped)
    }
}
