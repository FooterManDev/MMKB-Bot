package io.github.footermandev.mmkb

import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object Http {
    private val c = HttpClient(CIO)

    private const val MIN_NON_LINK_LEN = 100
    private const val MIN_VISIBLE_LEN = 100

    suspend fun fetch(url: String, previousEtag: String?): Result = coroutineScope {
        val resp: HttpResponse = c.get(url) {
            previousEtag?.let { header("If-None-Match", it) }
        }

        when(resp.status) {
            HttpStatusCode.OK -> {
                val body = resp.bodyAsText()
                val etag = resp.headers["ETag"]
                Result(body, etag)
            }

            HttpStatusCode.NotModified -> {
                Result(null, previousEtag)
            }
            else -> throw RuntimeException("HTTP ${resp.status.value} >> ::fetch")
        }
    }

    suspend fun fetchChapterAnchors(url: String): Map<String, String> = coroutineScope {
        val html = c.get(url).bodyAsText()

        val re = Regex("""<h([1-6])\b[^>]*\bid\s*=\s*["']([^"']+)["'][^>]*>(.*?)</h\1>""", RegexOption.IGNORE_CASE)

        val map = mutableMapOf<String, String>()
        for(m in re.findAll(html)) {
            val id = m.groupValues[2]
            val rawInner = m.groupValues[3]
            val title = unescapeHtmlEntities(rawInner.replace(Regex("<[^>]+>"), "").trim())
            if(!id.endsWith(".topic")) map[id] = title.ifEmpty { id }
        }

        if(map.isEmpty()) {
            val idOnlyRe = Regex("""\b(id)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            idOnlyRe.findAll(html).forEach {
                val id = it.groupValues[2]
                if (!id.endsWith(".topic")) map.putIfAbsent(id, id)
            }
        }

        map.toMap()
    }

    private fun unescapeHtmlEntities(s: String): String {
        var out = s
        val named = mapOf(
            "&nbsp;" to " ",
            "&amp;" to "&",
            "&lt;" to "<",
            "&gt;" to ">",
            "&quot;" to "\"",
            "&#39;" to "'"
        )
        named.forEach { (k, v) -> out = out.replace(k, v) }

        out = out.replace(Regex("&#(\\d+);")) { m ->
            val code = m.groupValues[1].toIntOrNull()
            code?.toChar()?.toString() ?: m.value
        }

        out = out.replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            code?.toChar()?.toString() ?: m.value
        }

        return out
    }

    private fun extractBestVisibleText(rawHtml: String): String? {
        var s = rawHtml

        s = s.replace(Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE), "")

        val anchorRegex = Regex("""<a\b[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val anchorTexts = anchorRegex.findAll(s)
            .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }
            .map { unescapeHtmlEntities(it) }
            .filter { it.isNotBlank() }
            .toList()

        val withoutAnchors = s.replace(anchorRegex, "")
        val nonLinkVisible = withoutAnchors.replace(Regex("<[^>]+>"), "").replace("\u00A0", " ").trim()

        val fullVisible = s.replace(Regex("<[^>]+>"), "").replace("\u00A0", " ").trim()

        val nonLinkUnescaped = unescapeHtmlEntities(nonLinkVisible)
        val fullUnescaped = unescapeHtmlEntities(fullVisible)

        if (nonLinkUnescaped.length >= MIN_NON_LINK_LEN) return nonLinkUnescaped

        if (fullUnescaped.length >= MIN_VISIBLE_LEN) return fullUnescaped

        if (nonLinkUnescaped.isNotBlank() && anchorTexts.isNotEmpty()) {
            val combined = (listOf(nonLinkUnescaped) + anchorTexts).joinToString(" ").replace(Regex("\\s+"), " ").trim()
            if (combined.isNotBlank()) return combined
        }

        if (anchorTexts.isNotEmpty()) {
            return anchorTexts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        }

        if (nonLinkUnescaped.isNotBlank()) return nonLinkUnescaped
        if (fullUnescaped.isNotBlank()) return fullUnescaped
        return null
    }

    private fun clean(raw: String, limit: Int = 300): String {
        val stripped = raw.replace(Regex("<[^>]+>"), "").replace("\u00A0", " ").trim()
        val unescaped = unescapeHtmlEntities(stripped)
        val normalized = unescaped.replace(Regex("\\s+"), " ")
        return if (normalized.length > limit) normalized.take(limit) + "..." else normalized
    }

    suspend fun fetchPageSnippet(url: String, chapter: String?): String = coroutineScope {
        val html = c.get(url).bodyAsText()
        val limit = 300

        fun c(raw: String): String = clean(raw, limit)

        fun firstBlockAfter(startIdx: Int): Pair<String, String?>? {
            val start = startIdx.coerceAtMost(html.length)
            val sub = html.substring(start)

            val tags = listOf("p", "div", "section", "article", "li", "blockquote", "pre", "table")
            for (tag in tags) {
                val regex =
                    Regex("""<${tag}\b[^>]*>(.*?)</${tag}>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                regex.find(sub)?.let { m ->
                    val rawBlock = m.groupValues[1]
                    val segments = rawBlock.split(Regex("""(?i)<\s*p\s*/\s*>|<\s*br\b[^>]*>"""))
                    for (seg in segments) {
                        val best = extractBestVisibleText(seg)
                        if (best != null) return Pair(best, tag)
                    }

                }
            }

            val betweenTagRegex = Regex(">([^<]{30,})<", RegexOption.DOT_MATCHES_ALL)
            betweenTagRegex.find(sub)?.let { m ->
                val textBetween = m.groupValues[1].trim()
                if (!textBetween.contains(Regex("""\b(src|alt|class|http:|https:|data:|=)\b""", RegexOption.IGNORE_CASE))) {
                    extractBestVisibleText(textBetween)?.let { return Pair(it, "text-between-tags") }
                }
            }

            val textNodeRegex = Regex("""([^<>]{60,})""", RegexOption.DOT_MATCHES_ALL)
            textNodeRegex.find(sub)?.let { m ->
                val txt = m.groupValues[1].trim()
                if (!txt.contains(Regex("""\b(src|alt|class|http:|https:|data:|=)\b""", RegexOption.IGNORE_CASE))) {
                    extractBestVisibleText(txt)?.let { return Pair(it, "loose-text") }
                }
            }

            return null
        }

        if(chapter != null) {
            val pageKey = try {
                java.net.URI(url).path.trimEnd('/').substringAfterLast('/')
            } catch (_: Exception) { null }

            val topicFile = pageKey?.let { TopicIndex.topicFileNameFor(it) }
            if(!topicFile.isNullOrBlank()) {
                try {
                    val rawTopicUrl = "https://raw.githubusercontent.com/FooterManDev/Modded-Minecraft-Knowledge-Book/refs/heads/master/Writerside/topics/$topicFile"
                    val topicRaw = c.get(rawTopicUrl).bodyAsText()

                    val chapRegex = Regex(
                        """<chapter\b[^>]*\bid\s*=\s*['"]${Regex.escape(chapter)}['"][^>]*>(.*?)</chapter>""",
                        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                    )
                    chapRegex.find(topicRaw)?.let { m ->
                        val inner = m.groupValues[1]
                        // split on Writerside separators (<p/> and <br/>) and try to extract the best visible text
                        val segments = inner.split(Regex("""(?i)<\s*p\s*/\s*>|<\s*br\b[^>]*>"""))
                        for (seg in segments) {
                            extractBestVisibleText(seg)?.let { best ->
                                return@coroutineScope c(best)
                            }
                        }
                        // if none of the segments contained good text, try whole inner block
                        extractBestVisibleText(inner)?.let { best ->
                            return@coroutineScope c(best)
                        }
                    }
                } catch (t: Throwable) {
                    // network/parse errors -> fall back to scraping rendered page
                    t.printStackTrace()
                }
            }
        }

        val fallback = firstBlockAfter(0)
        if (fallback != null) {
            println("DEBUG: fallback block tag=${fallback.second}")
            return@coroutineScope clean(fallback.first)
        }

        println("DEBUG: No snippet found")
        return@coroutineScope ""
    }

    fun startPollingTree(
        rawUrl: String,
        initialDelayMinutes: Long = 0,
        intervalMin: Long = 5,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ): Job = scope.launch {
        if(initialDelayMinutes > 0) delay(initialDelayMinutes * 60_000L)
        while(isActive) {
            try {
                TopicIndex.perhapsReloadTree(rawUrl)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
            delay(intervalMin * 60_000L)
        }
    }

    @Serializable
    data class Result(val body: String? = null, val etag: String? = null)


}