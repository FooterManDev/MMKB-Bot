package io.github.footermandev.mmkb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import nl.adaptivity.xmlutil.serialization.XML
import java.util.concurrent.ConcurrentHashMap

object TopicIndex {
    private val xml = XML {
        defaultPolicy {
            pedantic = false
            ignoreUnknownChildren()
            ignoreNamespaces()
        }
    }

    private var idx: Map<String, String> = emptyMap()
    private var topicFiles: Map<String, String> = emptyMap()
    private var chapters = emptyMap<String, Map<String, String>>()
    private var lastSha: String? = null

    suspend fun perhapsReloadTree(rawUrl: String) {
        val (xmlBody, newEtag) = Http.fetch(rawUrl, lastSha)

        if (xmlBody == null) {
            println("✔ .tree unchanged; skipping")
            return
        }
        val xmlTrim = xmlBody.replaceFirst(Regex("""<!DOCTYPE[^>]*>""", RegexOption.DOT_MATCHES_ALL), "")

        val profile = xml.decodeFromString<InstanceProfile>(xmlTrim)

        val newIdx = ConcurrentHashMap<String, String>()
        val newChaps = ConcurrentHashMap<String, Map<String, String>>()
        val newTopicFiles = ConcurrentHashMap<String, String>()

        suspend fun recurse(el: ToCElement) {
            el.topic?.let {
                val key = it.removeSuffix(".topic").lowercase()
                val pageUrl = "https://mmkb.pages.dev/$key"
                newIdx[key] = pageUrl
                newTopicFiles[key] = it
                newChaps[key] = Http.fetchChapterAnchors(pageUrl).also { map ->
                    println("DEBUG: Anchors for page=$key -> ${map.keys} (titles: ${map.values.take(5)}")
                }
            }
            el.children?.forEach { recurse(it) }
        }
        withContext(Dispatchers.IO) {
            profile.tocElements.forEach { recurse(it) }
        }

        idx = newIdx
        chapters = newChaps
        topicFiles = newTopicFiles
        lastSha = newEtag

        println("⟳ Topic index reloaded; new ETag: $newEtag")
    }

    fun lookup(page: String, chapter: String?): String? =
        idx[page.lowercase()]?.let { chapter?.let { ch -> "$it#$ch" } ?: it }

    fun currentKeys(): Set<String> = idx.keys
    fun chapterKeysFor(page: String): Set<String> = chapters[page.lowercase()]?.keys ?: emptySet()
    fun chapterTitleFor(page: String, chapterId: String): String? =
        chapters[page.lowercase()]?.get(chapterId) ?: chapterId
    fun topicFileNameFor(page: String): String? = topicFiles[page.lowercase()]
}