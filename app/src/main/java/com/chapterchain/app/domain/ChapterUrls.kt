package com.chapterchain.app.domain

import java.net.URI

/** A chapter address of the form https://www.wuxiaworld.com/novel/{novel}/{chapter}. */
data class ChapterRef(val url: String, val novelSlug: String, val chapterSlug: String)

object ChapterUrls {
    const val SITE = "https://www.wuxiaworld.com"

    private val SLUG = Regex("[A-Za-z0-9][A-Za-z0-9._~%-]*")
    private val NUMBERED = Regex("(?:^|-)(?:chapter|ch)-?(\\d+)", RegexOption.IGNORE_CASE)
    private val TRAILING = Regex("-(\\d+)$")
    private val STEM_AND_NUMBER = Regex("(.*?)(\\d+)")
    private val TITLE_NUMBER = Regex("\\bchapter\\s+(\\d+)", RegexOption.IGNORE_CASE)

    /** Returns null for anything that is not a chapter page on the site. */
    fun parse(input: String?): ChapterRef? {
        var text = input?.trim().orEmpty()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        if (!text.contains("://")) text = "https://$text"
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase()
        if (host != "www.wuxiaworld.com" && host != "wuxiaworld.com") return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null
        val parts = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.size != 3 || !parts[0].equals("novel", ignoreCase = true)) return null
        val novel = parts[1]
        val chapter = parts[2]
        if (!SLUG.matches(novel) || !SLUG.matches(chapter)) return null
        return ChapterRef("$SITE/novel/$novel/$chapter", novel, chapter)
    }

    fun isSameChapter(a: String?, b: String?): Boolean {
        val x = parse(a) ?: return false
        val y = parse(b) ?: return false
        return x.novelSlug.equals(y.novelSlug, ignoreCase = true) &&
            x.chapterSlug.equals(y.chapterSlug, ignoreCase = true)
    }

    /**
     * True when two chapter addresses differ only in their trailing number and [candidate]'s is not
     * higher. Used to reject a "previous" link that was mistaken for "next". Slugs with different
     * stems (a new volume, say) are never treated as earlier.
     */
    fun isEarlierInSameSeries(candidate: String, current: String): Boolean {
        val a = parse(candidate)?.chapterSlug?.let { STEM_AND_NUMBER.matchEntire(it) } ?: return false
        val b = parse(current)?.chapterSlug?.let { STEM_AND_NUMBER.matchEntire(it) } ?: return false
        if (!a.groupValues[1].equals(b.groupValues[1], ignoreCase = true)) return false
        val x = a.groupValues[2].toLongOrNull() ?: return false
        val y = b.groupValues[2].toLongOrNull() ?: return false
        return x <= y
    }

    fun chapterNumber(chapterSlug: String): Int? {
        val named = NUMBERED.findAll(chapterSlug).lastOrNull()
        if (named != null) return named.groupValues[1].toIntOrNull()
        return TRAILING.find(chapterSlug)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** For slugs with no number: "Chapter 12: The Pill" gives 12. */
    fun numberFromTitle(title: String?): Int? =
        title?.let { TITLE_NUMBER.find(it) }?.groupValues?.get(1)?.toIntOrNull()

    fun titleFromSlug(slug: String): String =
        slug.split('-').filter { it.isNotEmpty() }
            .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

    fun chapterTitleFromSlug(chapterSlug: String): String =
        chapterNumber(chapterSlug)?.let { "Chapter $it" } ?: titleFromSlug(chapterSlug)
}
