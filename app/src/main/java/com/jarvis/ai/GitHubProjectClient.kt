package com.jarvis.ai

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal GitHub Git-Data client.
 * Uses a user-supplied fine-grained token; credentials never enter model prompts or tool output.
 * All source changes are committed atomically to a dedicated non-main branch.
 */
internal class GitHubProjectClient(
    private val owner: String,
    private val repository: String,
    private val token: String,
    private val branch: String = "jarvis-agent"
) {
    private val repoPath = "/repos/${segment(owner)}/${segment(repository)}"

    fun status(): String {
        requireConfigured()
        val repo = request("GET", repoPath)
        val branchInfo = request("GET", "$repoPath/branches/${segment(branch)}")
        return buildString {
            appendLine("GitHub: ${repo.optString("full_name")}")
            appendLine("Default branch: ${repo.optString("default_branch")}")
            appendLine("Working branch: ${branchInfo.optString("name")}")
            appendLine("Working commit: ${branchInfo.optJSONObject("commit")?.optString("sha")}")
            append("Authentication: OK")
        }
    }

    fun listFiles(ref: String = branch, limit: Int = 250): String {
        requireConfigured()
        val refInfo = request("GET", "$repoPath/commits/${segment(ref)}")
        val treeSha = refInfo.getJSONObject("commit").getJSONObject("tree").getString("sha")
        val tree = request("GET", "$repoPath/git/trees/${segment(treeSha)}?recursive=1")
        require(!tree.optBoolean("truncated")) { "Git tree truncated; narrow the query." }
        val entries = tree.optJSONArray("tree") ?: JSONArray()
        return (0 until entries.length()).mapNotNull { i ->
            val item = entries.optJSONObject(i) ?: return@mapNotNull null
            if (item.optString("type") == "blob") item.optString("path") else null
        }.take(limit.coerceIn(1, 500)).joinToString("\n").ifBlank { "Repository has no files." }
    }

    fun readFile(path: String, ref: String = branch): String {
        requireConfigured()
        validatePath(path)
        val encoded = path.split("/").joinToString("/") { segment(it) }
        val item = request("GET", "$repoPath/contents/$encoded?ref=${segment(ref)}")
        require(item.optString("type") == "file") { "Path is not a file." }
        require(item.optLong("size", Long.MAX_VALUE) <= MAX_FILE_BYTES) { "File exceeds 256 KiB read limit." }
        val encodedContent = item.optString("content").replace("\n", "")
        return String(Base64.decode(encodedContent, Base64.DEFAULT), Charsets.UTF_8)
    }

    /**
     * Atomic multi-file commit to a dedicated branch. Each file is a complete replacement.
     * The model must read existing files before proposing replacements. Main is never modified.
     */
    fun applyPatch(files: JSONArray, message: String): String {
        requireConfigured()
        require(files.length() in 1..MAX_PATCH_FILES) { "Patch must contain 1..$MAX_PATCH_FILES files." }
        require(message.isNotBlank() && message.length <= 120) { "Commit message must be 1..120 characters." }
        ensureBranch()
        val head = request("GET", "$repoPath/git/ref/heads/${segment(branch)}")
            .getJSONObject("object").getString("sha")
        val additions = JSONArray()
        val seen = mutableSetOf<String>()
        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val path = item.getString("path")
            val body = item.getString("content")
            validatePath(path)
            require(seen.add(path)) { "Duplicate path in patch: $path" }
            val bytes = body.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_FILE_BYTES) { "File too large: $path" }
            additions.put(JSONObject().put("path", path)
                .put("contents", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        }
        // GraphQL createCommitOnBranch performs one optimistic, atomic commit.
        // expectedHeadOid prevents overwriting another writer's newer branch head.
        val dollar = 36.toChar()
        val query = "mutation(${dollar}input: CreateCommitOnBranchInput!) { createCommitOnBranch(input: ${dollar}input) { commit { oid url } } }"
        val variables = JSONObject().put("input", JSONObject()
            .put("branch", JSONObject()
                .put("repositoryNameWithOwner", "$owner/$repository")
                .put("branchName", branch))
            .put("expectedHeadOid", head)
            .put("fileChanges", JSONObject().put("additions", additions))
            .put("message", JSONObject().put("headline", message)))
        val data = graphql(query, variables)
        val commit = data.getJSONObject("createCommitOnBranch").getJSONObject("commit")
        return "PATCH_COMMITTED\nBranch: $branch\nCommit: ${commit.getString("oid")}\nFiles: ${files.length()}\nCI: push workflow should start automatically."
    }

    fun downloadReleaseApk(cacheDir: java.io.File): java.io.File {
        requireConfigured()
        val currentHead = request("GET", "$repoPath/git/ref/heads/${segment(branch)}")
            .getJSONObject("object").getString("sha")
        val runs = request("GET", "$repoPath/actions/runs?branch=${segment(branch)}&event=push&per_page=20")
            .optJSONArray("workflow_runs") ?: JSONArray()
        for (i in 0 until runs.length()) {
            val run = runs.getJSONObject(i)
            if (run.optString("head_sha") != currentHead || run.optString("conclusion") != "success") continue
            val runId = run.optLong("id")
            val artifacts = request("GET", "$repoPath/actions/runs/$runId/artifacts")
                .optJSONArray("artifacts") ?: continue
            for (j in 0 until artifacts.length()) {
                val artifact = artifacts.getJSONObject(j)
                if (artifact.optString("name") != "jarvis-2.0-release" || artifact.optBoolean("expired")) continue
                val id = artifact.getLong("id")
                val connection = URL("https://api.github.com$repoPath/actions/artifacts/$id/zip")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = 20_000
                connection.readTimeout = 120_000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
                try {
                    val code = connection.responseCode
                    require(code == 200) { "Artifact download HTTP $code" }
                    cacheDir.mkdirs()
                    java.util.zip.ZipInputStream(connection.inputStream.buffered()).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (!entry.isDirectory && entry.name.substringAfterLast('/') == "app-release.apk") {
                                val output = java.io.File(cacheDir, "jarvis-release-$runId.apk")
                                var total = 0L
                                output.outputStream().buffered().use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val count = zip.read(buffer)
                                        if (count < 0) break
                                        total += count
                                        require(total <= 250L * 1024 * 1024) { "APK exceeds 250 MiB limit." }
                                        out.write(buffer, 0, count)
                                    }
                                }
                                require(output.isFile && output.length() > 0) { "Downloaded APK is empty." }
                                return output
                            }
                            zip.closeEntry()
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
        }
        error("No successful Release build exists for the current working-branch commit $currentHead. Refusing to install a stale APK.")
    }

    fun latestBuild(): String {
        requireConfigured()
        val response = request("GET", "$repoPath/actions/runs?branch=${segment(branch)}&event=push&per_page=5")
        val runs = response.optJSONArray("workflow_runs") ?: JSONArray()
        if (runs.length() == 0) return "BUILD_NOT_FOUND: no push workflow runs for branch $branch."
        val run = runs.getJSONObject(0)
        val currentHead = request("GET", "$repoPath/git/ref/heads/${segment(branch)}")
            .getJSONObject("object").getString("sha")
        val runHead = run.optString("head_sha")
        val runMatchesCurrent = runHead == currentHead
        val runId = run.optLong("id")
        val artifacts = request("GET", "$repoPath/actions/runs/$runId/artifacts")
            .optJSONArray("artifacts") ?: JSONArray()
        val artifactNames = (0 until artifacts.length()).mapNotNull { i ->
            artifacts.optJSONObject(i)?.takeIf { !it.optBoolean("expired") }?.optString("name")
        }
        val jobs = request("GET", "$repoPath/actions/runs/$runId/jobs?per_page=20")
            .optJSONArray("jobs") ?: JSONArray()
        val diagnostics = StringBuilder()
        for (i in 0 until jobs.length()) {
            val job = jobs.optJSONObject(i) ?: continue
            if (job.optString("conclusion") != "failure") continue
            diagnostics.appendLine("FAILED JOB: ${job.optString("name")} (id=${job.optLong("id")})")
            val steps = job.optJSONArray("steps") ?: JSONArray()
            for (j in 0 until steps.length()) {
                val step = steps.optJSONObject(j) ?: continue
                if (step.optString("conclusion") == "failure") {
                    diagnostics.appendLine("FAILED STEP: ${step.optString("name")}")
                }
            }
            diagnostics.appendLine(downloadJobLogs(job.optLong("id")).takeLast(9000))
        }
        return buildString {
            appendLine("Run: $runId")
            appendLine("Status: ${run.optString("status")}")
            appendLine("Conclusion: ${run.optString("conclusion")}")
            appendLine("Current branch head: $currentHead")
            appendLine("Run commit: $runHead")
            appendLine("Build matches current source: $runMatchesCurrent")
            appendLine("URL: ${run.optString("html_url")}")
            appendLine("Artifacts: ${artifactNames.joinToString().ifBlank { "none yet" }}")
            if (diagnostics.isNotEmpty()) appendLine("CI FAILURE DIAGNOSTICS:\\n$diagnostics")
        }
    }

    private fun downloadJobLogs(jobId: Long): String {
        if (jobId <= 0) return "No job id."
        val connection = URL("https://api.github.com$repoPath/actions/jobs/$jobId/logs")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
        try {
            if (connection.responseCode !in 200..299) return "Unable to download CI logs: HTTP ${connection.responseCode}"
            val output = StringBuilder()
            java.util.zip.ZipInputStream(connection.inputStream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && (entry.name.endsWith(".txt") || entry.name.endsWith(".log"))) {
                        val bytes = zip.readBytes()
                        output.appendLine("LOG FILE: ${entry.name}")
                        output.append(String(bytes, Charsets.UTF_8).takeLast(9000))
                    }
                    zip.closeEntry()
                }
            }
            return output.toString().takeLast(16_000).ifBlank { "CI logs were empty." }
        } catch (error: Exception) {
            return "CI log retrieval failed: ${error.javaClass.simpleName}"
        } finally {
            connection.disconnect()
        }
    }

    private fun ensureBranch() {
        val repo = request("GET", repoPath)
        val defaultBranch = repo.getString("default_branch")
        require(branch != defaultBranch) { "Safety stop: the working branch cannot be the repository default branch." }
        val existing = runCatching { request("GET", "$repoPath/git/ref/heads/${segment(branch)}") }.getOrNull()
        if (existing != null) return
        val base = request("GET", "$repoPath/git/ref/heads/${segment(defaultBranch)}")
            .getJSONObject("object").getString("sha")
        request("POST", "$repoPath/git/refs", JSONObject()
            .put("ref", "refs/heads/$branch").put("sha", base))
    }

    private fun graphql(query: String, variables: JSONObject): JSONObject {
        val response = request("POST", "/graphql",
            JSONObject().put("query", query).put("variables", variables))
        val errors = response.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val message = errors.optJSONObject(0)?.optString("message").orEmpty()
            error("GitHub GraphQL: ${message.take(300)}")
        }
        return response.getJSONObject("data")
    }

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty()
                error("GitHub HTTP $code: ${detail.take(240)}")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun requireConfigured() {
        require(owner.matches(Regex("[A-Za-z0-9-]{1,39}")) &&
            repository.matches(Regex("[A-Za-z0-9_.-]{1,100}")) &&
            token.isNotBlank() && token.length <= 500) {
            "Configure GitHub owner, repository and a fine-grained token."
        }
        require(branch.matches(Regex("[A-Za-z0-9._/-]{1,100}")) &&
            !branch.startsWith("/") && !branch.endsWith("/") && !branch.contains("..")) {
            "Invalid working branch name."
        }
    }

    private fun validatePath(path: String) {
        require(path.isNotBlank() && path.length <= 240 && !path.startsWith("/") &&
            !path.contains("\\") && path.split("/").none { it.isBlank() || it == "." || it == ".." }) {
            "Unsafe repository path."
        }
        val segments = path.split("/").map { it.lowercase() }
        val name = segments.last()
        require(segments.none { it == ".git" || it == ".env" || it.startsWith(".env.") ||
            it in setOf("secrets", "credentials", "keystores", "private-keys") }) {
            "Sensitive repository paths cannot be read or changed by the agent."
        }
        require(name !in setOf("local.properties", "gradle.properties", "keystore.properties",
            "secrets.properties", "google-services.json", "service-account.json", "credentials.json") &&
            listOf(".jks", ".keystore", ".p12", ".pfx", ".pem", ".key", ".mobileprovision")
                .none { name.endsWith(it) }) {
            "Sensitive configuration or signing material is blocked from agent access."
        }
    }

    private fun segment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private companion object {
        const val MAX_FILE_BYTES = 256 * 1024
        const val MAX_PATCH_FILES = 20
    }
}

        val query = "mutation(${dollar}input: CreateCommitOnBranchInput!) { createCommitOnBranch(input: ${dollar}input) { commit { oid url } } }"
        val variables = JSONObject().put("input", JSONObject()
            .put("branch", JSONObject()
                .put("repositoryNameWithOwner", "$owner/$repository")
                .put("branchName", branch))
            .put("expectedHeadOid", head)
            .put("fileChanges", JSONObject().put("additions", additions))
            .put("message", JSONObject().put("headline", message)))
        val data = graphql(query, variables)
        val commit = data.getJSONObject("createCommitOnBranch").getJSONObject("commit")
        return "PATCH_COMMITTED\nBranch: $branch\nCommit: ${commit.getString("oid")}\nFiles: ${files.length()}\nCI: push workflow should start automatically."
    }

    fun downloadReleaseApk(cacheDir: java.io.File): java.io.File {
        requireConfigured()
        val currentHead = request("GET", "$repoPath/git/ref/heads/${segment(branch)}")
            .getJSONObject("object").getString("sha")
        val runs = request("GET", "$repoPath/actions/runs?branch=${segment(branch)}&event=push&per_page=20")
            .optJSONArray("workflow_runs") ?: JSONArray()
        for (i in 0 until runs.length()) {
            val run = runs.getJSONObject(i)
            if (run.optString("head_sha") != currentHead || run.optString("conclusion") != "success") continue
            val runId = run.optLong("id")
            val artifacts = request("GET", "$repoPath/actions/runs/$runId/artifacts")
                .optJSONArray("artifacts") ?: continue
            for (j in 0 until artifacts.length()) {
                val artifact = artifacts.getJSONObject(j)
                if (artifact.optString("name") != "jarvis-2.0-release" || artifact.optBoolean("expired")) continue
                val id = artifact.getLong("id")
                val connection = URL("https://api.github.com$repoPath/actions/artifacts/$id/zip")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = 20_000
                connection.readTimeout = 120_000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
                try {
                    val code = connection.responseCode
                    require(code == 200) { "Artifact download HTTP $code" }
                    cacheDir.mkdirs()
                    java.util.zip.ZipInputStream(connection.inputStream.buffered()).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (!entry.isDirectory && entry.name.substringAfterLast('/') == "app-release.apk") {
                                val output = java.io.File(cacheDir, "jarvis-release-$runId.apk")
                                var total = 0L
                                output.outputStream().buffered().use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val count = zip.read(buffer)
                                        if (count < 0) break
                                        total += count
                                        require(total <= 250L * 1024 * 1024) { "APK exceeds 250 MiB limit." }
                                        out.write(buffer, 0, count)
                                    }
                                }
                                require(output.isFile && output.length() > 0) { "Downloaded APK is empty." }
                                return output
                            }
                            zip.closeEntry()
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
        }
        error("No successful Release build exists for the current working-branch commit $currentHead. Refusing to install a stale APK.")
    }

    fun latestBuild(): String {
        requireConfigured()
        val response = request("GET", "$repoPath/actions/runs?branch=${segment(branch)}&event=push&per_page=5")
        val runs = response.optJSONArray("workflow_runs") ?: JSONArray()
        if (runs.length() == 0) return "BUILD_NOT_FOUND: no push workflow runs for branch $branch."
        val run = runs.getJSONObject(0)
        val currentHead = request("GET", "$repoPath/git/ref/heads/${segment(branch)}")
            .getJSONObject("object").getString("sha")
        val runHead = run.optString("head_sha")
        val runMatchesCurrent = runHead == currentHead
        val runId = run.optLong("id")
        val artifacts = request("GET", "$repoPath/actions/runs/$runId/artifacts")
            .optJSONArray("artifacts") ?: JSONArray()
        val artifactNames = (0 until artifacts.length()).mapNotNull { i ->
            artifacts.optJSONObject(i)?.takeIf { !it.optBoolean("expired") }?.optString("name")
        }
        val jobs = request("GET", "$repoPath/actions/runs/$runId/jobs?per_page=20")
            .optJSONArray("jobs") ?: JSONArray()
        val diagnostics = StringBuilder()
        for (i in 0 until jobs.length()) {
            val job = jobs.optJSONObject(i) ?: continue
            if (job.optString("conclusion") != "failure") continue
            diagnostics.appendLine("FAILED JOB: ${job.optString("name")} (id=${job.optLong("id")})")
            val steps = job.optJSONArray("steps") ?: JSONArray()
            for (j in 0 until steps.length()) {
                val step = steps.optJSONObject(j) ?: continue
                if (step.optString("conclusion") == "failure") {
                    diagnostics.appendLine("FAILED STEP: ${step.optString("name")}")
                }
            }
            diagnostics.appendLine(downloadJobLogs(job.optLong("id")).takeLast(9000))
        }
        return buildString {
            appendLine("Run: $runId")
            appendLine("Status: ${run.optString("status")}")
            appendLine("Conclusion: ${run.optString("conclusion")}")
            appendLine("Current branch head: $currentHead")
            appendLine("Run commit: $runHead")
            appendLine("Build matches current source: $runMatchesCurrent")
            appendLine("URL: ${run.optString("html_url")}")
            appendLine("Artifacts: ${artifactNames.joinToString().ifBlank { "none yet" }}")
            if (diagnostics.isNotEmpty()) appendLine("CI FAILURE DIAGNOSTICS:\\n$diagnostics")
        }
    }

    private fun downloadJobLogs(jobId: Long): String {
        if (jobId <= 0) return "No job id."
        val connection = URL("https://api.github.com$repoPath/actions/jobs/$jobId/logs")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
        try {
            if (connection.responseCode !in 200..299) return "Unable to download CI logs: HTTP ${connection.responseCode}"
            val output = StringBuilder()
            java.util.zip.ZipInputStream(connection.inputStream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && (entry.name.endsWith(".txt") || entry.name.endsWith(".log"))) {
                        val bytes = zip.readBytes()
                        output.appendLine("LOG FILE: ${entry.name}")
                        output.append(String(bytes, Charsets.UTF_8).takeLast(9000))
                    }
                    zip.closeEntry()
                }
            }
            return output.toString().takeLast(16_000).ifBlank { "CI logs were empty." }
        } catch (error: Exception) {
            return "CI log retrieval failed: ${error.javaClass.simpleName}"
        } finally {
            connection.disconnect()
        }
    }

    private fun ensureBranch() {
        val repo = request("GET", repoPath)
        val defaultBranch = repo.getString("default_branch")
        require(branch != defaultBranch) { "Safety stop: the working branch cannot be the repository default branch." }
        val existing = runCatching { request("GET", "$repoPath/git/ref/heads/${segment(branch)}") }.getOrNull()
        if (existing != null) return
        val base = request("GET", "$repoPath/git/ref/heads/${segment(defaultBranch)}")
            .getJSONObject("object").getString("sha")
        request("POST", "$repoPath/git/refs", JSONObject()
            .put("ref", "refs/heads/$branch").put("sha", base))
    }

    private fun graphql(query: String, variables: JSONObject): JSONObject {
        val response = request("POST", "/graphql",
            JSONObject().put("query", query).put("variables", variables))
        val errors = response.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val message = errors.optJSONObject(0)?.optString("message").orEmpty()
            error("GitHub GraphQL: ${message.take(300)}")
        }
        return response.getJSONObject("data")
    }

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("User-Agent", "Jarvis-Android-Agent")
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty()
                error("GitHub HTTP $code: ${detail.take(240)}")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun requireConfigured() {
        require(owner.matches(Regex("[A-Za-z0-9-]{1,39}")) &&
            repository.matches(Regex("[A-Za-z0-9_.-]{1,100}")) &&
            token.isNotBlank() && token.length <= 500) {
            "Configure GitHub owner, repository and a fine-grained token."
        }
        require(branch.matches(Regex("[A-Za-z0-9._/-]{1,100}")) &&
            !branch.startsWith("/") && !branch.endsWith("/") && !branch.contains("..")) {
            "Invalid working branch name."
        }
    }

    private fun validatePath(path: String) {
        require(path.isNotBlank() && path.length <= 240 && !path.startsWith("/") &&
            !path.contains("\\") && path.split("/").none { it.isBlank() || it == "." || it == ".." }) {
            "Unsafe repository path."
        }
        require(!path.startsWith(".git/")) { "Git metadata cannot be edited." }
    }

    private fun segment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private companion object {
        const val MAX_FILE_BYTES = 256 * 1024
        const val MAX_PATCH_FILES = 20
    }
}
