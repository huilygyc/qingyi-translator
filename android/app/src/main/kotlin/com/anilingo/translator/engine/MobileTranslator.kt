package com.anilingo.translator.engine

import android.content.Context
import android.text.Html
import android.util.LruCache
import com.anilingo.translator.model.AppStateBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Low-Latency Concurrent-Racing Translator for Android:
 * - 'auto_free': Races Google dict-chrome + China-direct Youdao Mobile concurrently (first valid wins!)
 * - 'cn_direct': Mainland China zero-proxy direct (Youdao Mobile + MyMemory)
 * - 'deepseek': DeepSeek / OpenAI-compatible LLM with context & anime glossary
 * - 'pc_lan': Desktop LAN Companion Bridge
 */
object MobileTranslator {
    private val cache = LruCache<String, String>(400)
    private val recentDialogue = ArrayDeque<Pair<String, String>>()
    // Detached IO scope so winner returns IMMEDIATELY without waiting for blocked/hanging HttpURLConnection losers!
    private val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var googleCooldownUntilMs: Long = 0L

    fun clearCache() {
        cache.evictAll()
    }

    suspend fun translate(rawText: String, forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return@withContext ""

        val cfg = AppStateBus.engineConfig.value
        val glossary = AppStateBus.glossary.value
        glossary[clean]?.let { return@withContext it }

        val cacheKey = "${cfg.transEngine}:${cfg.sourceLang}->${cfg.targetLang}:${glossary.size}::$clean"
        if (!forceRefresh) {
            cache.get(cacheKey)?.let { return@withContext it }
        }

        var result = ""
        if (cfg.transEngine == "pc_lan" && cfg.pcLanUrl.isNotBlank()) {
            result = runCatching { translateViaPcLan(cfg.pcLanUrl, clean) }.getOrDefault("")
        }
        if (result.isBlank() && cfg.transEngine == "deepseek" && cfg.llmApiKey.isNotBlank()) {
            result = runCatching { translateViaLlm(clean, glossary) }.getOrDefault("")
        }
        if (result.isBlank()) {
            result = translateViaFreeRacing(clean, glossary, cfg.transEngine)
        }

        val postFixed = postApplyGlossary(clean, result, glossary)
        if (postFixed.isNotBlank()) {
            cache.put(cacheKey, postFixed)
            synchronized(recentDialogue) {
                recentDialogue.addLast(clean to postFixed)
                while (recentDialogue.size > 4) recentDialogue.removeFirst()
            }
        }
        postFixed.ifBlank { clean }
    }

    suspend fun syncGlossaryFromPcLan(context: Context, pcLanUrl: String): Int = withContext(Dispatchers.IO) {
        val base = pcLanUrl.trim().trimEnd('/')
        if (base.isEmpty()) return@withContext -1
        // 1. Pull glossary from Desktop PC LAN Bridge
        val getConn = (URL("$base/api/glossary").openConnection() as HttpURLConnection).apply {
            connectTimeout = 3500
            readTimeout = 3500
            requestMethod = "GET"
        }
        val body = getConn.inputStream.bufferedReader().use(BufferedReader::readText)
        val gObj = JSONObject(body).optJSONObject("glossary") ?: return@withContext 0
        val pulled = LinkedHashMap<String, String>()
        val keys = gObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = gObj.optString(k, "").trim()
            if (k.isNotBlank() && v.isNotBlank()) pulled[k] = v
        }
        AppStateBus.mergeGlossary(context, pulled)
        clearCache()

        // 2. Push merged glossary back to Desktop PC so both devices stay in sync
        runCatching {
            val merged = AppStateBus.glossary.value
            val outObj = JSONObject()
            merged.forEach { (k, v) -> outObj.put(k, v) }
            val postConn = (URL("$base/api/glossary").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3000
                readTimeout = 3000
                setRequestProperty("Content-Type", "application/json")
            }
            postConn.outputStream.use {
                it.write(JSONObject().put("glossary", outObj).toString().toByteArray(Charsets.UTF_8))
            }
            postConn.inputStream.bufferedReader().use(BufferedReader::readText)
        }
        AppStateBus.glossary.value.size
    }

    suspend fun pingPcLan(pcLanUrl: String): Long = withContext(Dispatchers.IO) {
        val base = pcLanUrl.trim().trimEnd('/')
        if (base.isEmpty()) return@withContext -1L
        val t0 = System.currentTimeMillis()
        runCatching {
            val conn = (URL("$base/api/ping").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                requestMethod = "GET"
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching -1L
                val body = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                if (JSONObject(body).optBoolean("ok", false)) {
                    (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                } else {
                    -1L
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(-1L)
    }

    private fun preApplyGlossary(text: String, glossary: Map<String, String>): Pair<String, List<Pair<String, String>>> {
        var out = text
        val placeholders = mutableListOf<Pair<String, String>>()
        glossary.entries.sortedByDescending { it.key.length }.forEach { (src, dst) ->
            if (src.isNotBlank()) {
                val idx = placeholders.size.toString()
                val token = "[#$idx#]"
                val replaced = if (src.matches(Regex("^[A-Za-z0-9_ ]+$"))) {
                    out.replace(Regex("\\b${Regex.escape(src)}\\b", RegexOption.IGNORE_CASE), token)
                } else {
                    out.replace(src, token)
                }
                if (replaced != out) {
                    out = replaced
                    placeholders.add(idx to dst)
                }
            }
        }
        return out to placeholders
    }

    private fun restorePlaceholders(translated: String, placeholders: List<Pair<String, String>>): String {
        var out = translated
        placeholders.forEach { (idx, dst) ->
            val regex = Regex("[\\[\\uFF3B【]\\s*[#\\uFF03]\\s*${Regex.escape(idx)}\\s*[#\\uFF03]\\s*[\\]\\uFF3D】]")
            out = out.replace(regex, dst)
        }
        return out
    }

    private fun postApplyGlossary(orig: String, trans: String, glossary: Map<String, String>): String {
        var out = trans
        glossary.entries.sortedByDescending { it.key.length }.forEach { (src, dst) ->
            if (orig.contains(src) && out.contains(src)) out = out.replace(src, dst)
        }
        return out.trim()
    }

    internal suspend fun raceStaggered(
        primary: List<() -> String>,
        hedge: List<() -> String>,
        hedgeDelayMs: Long = 400L,
        timeoutMs: Long = 5500L,
    ): String {
        val winner = CompletableDeferred<String>()
        val primaryAllFailed = CompletableDeferred<Unit>()
        val primaryRemaining = AtomicInteger(primary.size)
        val totalRemaining = AtomicInteger(primary.size + hedge.size)

        if (primary.isEmpty() && hedge.isEmpty()) return ""
        if (primary.isEmpty()) primaryAllFailed.complete(Unit)

        primary.forEach { fn ->
            raceScope.launch {
                val res = runCatching { fn() }.getOrDefault("")
                if (res.isNotBlank()) {
                    winner.complete(res)
                } else {
                    if (primaryRemaining.decrementAndGet() == 0) {
                        primaryAllFailed.complete(Unit)
                    }
                    if (totalRemaining.decrementAndGet() == 0) {
                        winner.complete("")
                    }
                }
            }
        }

        val hedgeJob = if (hedge.isNotEmpty()) {
            raceScope.launch {
                withTimeoutOrNull(hedgeDelayMs) { primaryAllFailed.await() }
                if (!winner.isCompleted) {
                    hedge.forEach { fn ->
                        raceScope.launch {
                            val res = runCatching { fn() }.getOrDefault("")
                            if (res.isNotBlank()) {
                                winner.complete(res)
                            } else if (totalRemaining.decrementAndGet() == 0) {
                                winner.complete("")
                            }
                        }
                    }
                }
            }
        } else {
            null
        }

        val result = withTimeoutOrNull(timeoutMs) { winner.await() } ?: ""
        hedgeJob?.cancel()
        return result
    }

    private fun resolveEffectiveSourceLang(configuredSl: String, text: String): String {
        val guessed = guessLang(text)
        if (configuredSl == "auto" || configuredSl.isBlank()) return guessed
        // Auto-correct obvious script mismatch (e.g. user left mode on 'ja' while translating pure English text)
        val hasKana = Regex("[\\u3040-\\u30FF]").containsMatchIn(text)
        val hasHangul = Regex("[\\uAC00-\\uD7AF]").containsMatchIn(text)
        val hasCjk = Regex("[\\u4E00-\\u9FFF]").containsMatchIn(text)
        val hasLatin = Regex("[A-Za-z]{2,}").containsMatchIn(text)
        if (configuredSl == "ja" && hasLatin && !hasKana && !hasCjk) return "en"
        if (configuredSl == "en" && (hasKana || hasHangul)) return guessed
        if (configuredSl == "ko" && !hasHangul && (hasKana || hasLatin)) return guessed
        return configuredSl
    }

    private suspend fun translateViaFreeRacing(text: String, glossary: Map<String, String>, mode: String): String {
        val cfg = AppStateBus.engineConfig.value
        val (prepared, placeholders) = preApplyGlossary(text, glossary)
        val effectiveSl = resolveEffectiveSourceLang(cfg.sourceLang, text)
        val googleSl = if (cfg.sourceLang == "auto") "auto" else effectiveSl
        val tl = cfg.targetLang

        val googleAllowed = mode != "cn_direct" && System.currentTimeMillis() >= googleCooldownUntilMs

        val winner = if (!googleAllowed) {
            raceStaggered(
                primary = listOf { callYoudaoMobile(prepared, effectiveSl, tl) },
                hedge = listOf { callMyMemory(prepared, effectiveSl, tl) },
                hedgeDelayMs = 350L,
            )
        } else {
            raceStaggered(
                primary = listOf(
                    { callYoudaoMobile(prepared, effectiveSl, tl) },
                    {
                        val g = runCatching { callGoogleChromeDict(prepared, googleSl, tl) }.getOrDefault("")
                        if (g.isBlank()) {
                            // Back off Google briefly if unreachable on mainland China network
                            googleCooldownUntilMs = System.currentTimeMillis() + 90_000L
                        }
                        g
                    },
                ),
                hedge = listOf(
                    { callMyMemory(prepared, effectiveSl, tl) },
                    { callGoogleGtx(prepared, googleSl, tl) },
                ),
                hedgeDelayMs = 420L,
            )
        }
        return restorePlaceholders(winner.ifBlank { prepared }, placeholders)
    }

    private fun callGoogleChromeDict(prepared: String, sl: String, tl: String): String {
        val q = URLEncoder.encode(prepared, "UTF-8")
        val conn = (URL("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=$sl&tl=$tl&q=$q").openConnection() as HttpURLConnection).apply {
            connectTimeout = 2500
            readTimeout = 2500
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            val raw = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val arr = JSONArray(raw)
            if (arr.length() > 0) {
                val first = arr.get(0)
                if (first is JSONArray && first.length() > 0) return first.getString(0).trim()
                if (first is String) return first.trim()
            }
            ""
        } finally {
            conn.disconnect()
        }
    }

    private fun callGoogleGtx(prepared: String, sl: String, tl: String): String {
        val q = URLEncoder.encode(prepared, "UTF-8")
        val conn = (URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$q").openConnection() as HttpURLConnection).apply {
            connectTimeout = 2800
            readTimeout = 2800
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            val raw = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val arr = JSONArray(raw).optJSONArray(0) ?: return ""
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                arr.optJSONArray(i)?.optString(0)?.let { sb.append(it) }
            }
            sb.toString().trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun callYoudaoMobile(prepared: String, sl: String, tl: String): String {
        if (!tl.startsWith("zh")) return ""
        val cleanInput = prepared.replace("\n", " ").trim()
        if (cleanInput.isEmpty()) return ""
        val guessed = if (sl == "auto") guessLang(cleanInput) else sl
        val ydType = when (guessed) {
            "ja" -> "JA2ZH_CN"
            "en" -> "EN2ZH_CN"
            "ko" -> "KR2ZH_CN"
            else -> "AUTO"
        }
        val form = "inputtext=${URLEncoder.encode(cleanInput, "UTF-8")}&type=$ydType"
        for (endpoint in listOf("https://m.youdao.com/translate", "http://m.youdao.com/translate")) {
            val res = runCatching {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 3000
                    readTimeout = 3200
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    setRequestProperty("Referer", endpoint)
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                    setRequestProperty("Connection", "close")
                }
                try {
                    conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) return@runCatching ""
                    val page = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                    val m = Regex("""<ul id="translateResult">\s*<li>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).find(page)
                    val rawVal = m?.groupValues?.getOrNull(1) ?: return@runCatching ""
                    val plain = Html.fromHtml(rawVal, Html.FROM_HTML_MODE_LEGACY).toString().trim()
                    if (plain.isNotBlank() && plain != cleanInput) plain else ""
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault("")
            if (res.isNotBlank()) return res
        }
        return ""
    }

    private fun callMyMemory(prepared: String, sl: String, tl: String): String {
        val srcGuess = if (sl == "auto") guessLang(prepared) else sl
        val pair = URLEncoder.encode("$srcGuess|$tl", "UTF-8")
        val q = URLEncoder.encode(prepared, "UTF-8")
        val conn = (URL("https://api.mymemory.translated.net/get?q=$q&langpair=$pair").openConnection() as HttpURLConnection).apply {
            connectTimeout = 4200
            readTimeout = 4200
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            val raw = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val txt = JSONObject(raw).optJSONObject("responseData")?.optString("translatedText", "")?.trim() ?: ""
            val upper = txt.uppercase()
            if (txt.isBlank() || upper.contains("MYMEMORY WARNING") || upper.contains("INVALID LANGUAGE PAIR")) "" else txt
        } finally {
            conn.disconnect()
        }
    }

    private fun translateViaLlm(text: String, glossary: Map<String, String>): String {
        val cfg = AppStateBus.engineConfig.value
        val base = cfg.llmApiBase.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val glossLines = glossary.entries.take(25).joinToString("\n") { "${it.key} -> ${it.value}" }
        val ctxLines = synchronized(recentDialogue) {
            recentDialogue.joinToString("\n") { "原文：${it.first} => 译文：${it.second}" }
        }
        val sysPrompt = buildString {
            append("你是资深字幕翻译。将外语台词自然地道地译为${cfg.targetLang}，只输出译文本身。")
            if (glossLines.isNotBlank()) append("\n\n专有名词译法：\n").append(glossLines)
            if (ctxLines.isNotBlank()) append("\n\n前文参考（勿重复输出）：\n").append(ctxLines)
        }

        val payload = JSONObject().apply {
            put("model", cfg.llmModel.ifBlank { "deepseek-chat" })
            put("temperature", 0.2)
            put("max_tokens", 200)
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", sysPrompt))
                    .put(JSONObject().put("role", "user").put("content", text))
            )
        }
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 7000
            readTimeout = 7000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${cfg.llmApiKey.trim()}")
        }
        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val resp = conn.inputStream.bufferedReader().use(BufferedReader::readText)
        return JSONObject(resp)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
            .trim()
            .trim('「', '」', '"', '\'')
    }

    private fun translateViaPcLan(pcUrl: String, text: String): String {
        val endpoint = "${pcUrl.trim().trimEnd('/')}/api/translate"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 4000
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(JSONObject().put("text", text).toString().toByteArray(Charsets.UTF_8)) }
        val resp = conn.inputStream.bufferedReader().use(BufferedReader::readText)
        return JSONObject(resp).optString("translated", "").trim()
    }

    private fun guessLang(text: String): String {
        if (Regex("[\\u3040-\\u30FF]").containsMatchIn(text)) return "ja"
        if (Regex("[\\uAC00-\\uD7AF]").containsMatchIn(text)) return "ko"
        if (Regex("[\\u4E00-\\u9FFF]").containsMatchIn(text) && !Regex("[A-Za-z]{3,}").containsMatchIn(text)) return "ja"
        return "en"
    }
}
