package com.anilingo.translator.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class MobileReleaseInfo(
    val version: String,
    val tagName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSize: Long,
    val htmlUrl: String,
)

object MobileUpdater {
    private const val REPO = "huilygyc/qingyi-translator"
    private const val MANIFEST_URL = "https://github.com/$REPO/releases/latest/download/update_manifest.json"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val FALLBACK_HTML = "https://github.com/$REPO/releases/latest"

    fun getInstalledVersion(ctx: Context): String {
        return runCatching {
            val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            info.versionName ?: "1.5.0"
        }.getOrDefault("1.5.0")
    }

    fun parseVersion(raw: String): List<Int> {
        val cleaned = raw.trim().trimStart('v', 'V')
        val nums = Regex("\\d+").findAll(cleaned).map { it.value.toIntOrNull() ?: 0 }.toList()
        return if (nums.isEmpty()) listOf(0) else nums.take(4)
    }

    fun isNewer(remote: String, current: String): Boolean {
        val r = parseVersion(remote)
        val c = parseVersion(current)
        val n = maxOf(r.size, c.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun cleanNotes(raw: String): String {
        if (raw.isBlank()) return "包含体验优化与问题修复。"
        val out = mutableListOf<String>()
        for (line0 in raw.lines()) {
            var line = line0.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("### 下载安装") || line.startsWith("## 下载安装")) break
            if (line.startsWith("### ")) {
                line = line.removePrefix("### ").trim()
                if (line == "更新内容" || line == "更新日志") continue
            }
            line = line.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1").replace("`", "")
            if (line.startsWith("- ")) line = "• " + line.removePrefix("- ").trim()
            out.add(line)
        }
        return out.joinToString("\n").ifBlank { "包含体验优化与问题修复。" }
    }

    private fun httpGetString(urlStr: String, timeoutMs: Int = 8000): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "QingYi-Android-Updater")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchLatestRelease(): MobileReleaseInfo = withContext(Dispatchers.IO) {
        // 1. Prefer update_manifest.json (zero GitHub API rate limit)
        runCatching {
            val j = JSONObject(httpGetString(MANIFEST_URL))
            val ver = j.optString("version", "").trim().trimStart('v', 'V')
            if (ver.isNotBlank()) {
                return@withContext MobileReleaseInfo(
                    version = ver,
                    tagName = j.optString("tag_name", "v$ver"),
                    releaseNotes = cleanNotes(j.optString("release_notes", "")),
                    apkUrl = j.optString("apk_url", ""),
                    apkSize = j.optLong("apk_size", 0L),
                    htmlUrl = j.optString("html_url", FALLBACK_HTML),
                )
            }
        }

        // 2. Fallback: GitHub Releases API
        val j = JSONObject(httpGetString(API_URL))
        val tag = j.optString("tag_name", "").trim()
        val ver = tag.trimStart('v', 'V')
        if (ver.isBlank()) throw IllegalStateException("无法获取最新版本号")

        var apkUrl = ""
        var apkSize = 0L
        val assets = j.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (name.lowercase().endsWith(".apk")) {
                    apkUrl = a.optString("browser_download_url", "")
                    apkSize = a.optLong("size", 0L)
                    break
                }
            }
        }
        MobileReleaseInfo(
            version = ver,
            tagName = tag,
            releaseNotes = cleanNotes(j.optString("body", "")),
            apkUrl = apkUrl,
            apkSize = apkSize,
            htmlUrl = j.optString("html_url", FALLBACK_HTML),
        )
    }

    suspend fun downloadApk(
        ctx: Context,
        apkUrl: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val partFile = File(dir, "QingYi-update.apk.part")
        val targetFile = File(dir, "QingYi-update.apk")
        if (partFile.exists()) partFile.delete()

        val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "QingYi-Android-Updater")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("下载失败（HTTP ${conn.responseCode}）")
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastNotify = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastNotify >= 100L || (total > 0 && downloaded >= total)) {
                            onProgress(downloaded, total)
                            lastNotify = now
                        }
                    }
                }
            }
            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            targetFile
        } catch (e: Exception) {
            partFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    fun triggerApkInstall(ctx: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(ctx, "请允许“轻译”安装未知应用，开启后返回再点击安装", Toast.LENGTH_LONG).show()
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${ctx.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(permIntent)
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(installIntent)
        return true
    }
}
