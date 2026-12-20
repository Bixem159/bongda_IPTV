package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import java.util.Base64

/**
 * Parser for 24h.com.vn highlight cards.
 *
 * 24h renders the card title in <h3> / img[alt] while the first <a> often only wraps
 * a lazy-loaded <img> (src = data:image/gif placeholder, real image in data-original).
 * The old parser only read anchor text, so most cards fell back to "Highlight Bóng đá".
 */
object Highlight24Parser {

    private const val BASE = "https://www.24h.com.vn"

    fun parseHighlights(html: String, limit: Int = 25): List<FootballItem> {
        val results = ArrayList<FootballItem>()
        val seen = HashSet<String>()
        val articleRegex = Regex("""<article\b[\s\S]*?</article>""", RegexOption.IGNORE_CASE)
        val linkRegex = Regex(
            """href=["']([^"']*video-bong-da[^"']+)["'][^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        for (artMatch in articleRegex.findAll(html)) {
            val art = artMatch.value
            val linkMatch = linkRegex.find(art) ?: continue
            val rawHref = linkMatch.groupValues[1].trim()
            val href = if (rawHref.startsWith("http")) rawHref else "$BASE$rawHref"
            if (!seen.add(href)) continue

            var rawTitle = pickRawTitle(art, linkMatch.groupValues[2])
            rawTitle = rawTitle.replace(Regex("^Video bóng đá\\s*", RegexOption.IGNORE_CASE), "").trim()
            if (rawTitle.isEmpty()) rawTitle = "Highlight Bóng đá"
            val paren = Regex("""^(.*?)\s*\(([^)]+)\)$""").find(rawTitle)
            val title = (paren?.groupValues?.get(1)?.trim() ?: rawTitle).ifEmpty { "Highlight Bóng đá" }
            val league = paren?.groupValues?.get(2)?.trim().orEmpty().ifEmpty { "Highlight 24h" }
            val poster = pickImage(art)

            val matchPart = title.substringBefore(':', title).trim()
            val teams = matchPart.split(Regex("\\s+-\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            val homeTeam = if (teams.size >= 2) teams[0] else ""
            val awayTeam = if (teams.size >= 2) teams[1] else ""

            val encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(href.toByteArray(Charsets.UTF_8))

            results.add(
                FootballItem(
                    id = "hl24:$encoded",
                    provider = "HighLight 24h",
                    type = "highlight",
                    title = title,
                    league = league,
                    commentator = "",
                    homeTeam = homeTeam,
                    awayTeam = awayTeam,
                    homeLogo = "",
                    awayLogo = "",
                    poster = poster,
                    startTimeEpochSec = 0L,
                    isLive = false,
                    target = href
                )
            )
            if (results.size >= limit) break
        }
        return results
    }

    private fun pickImage(art: String): String {
        val regexes = listOf(
            Regex("""<img\b[^>]*\bdata-original=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<img\b[^>]*\bdata-src=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<img\b[^>]*\bsrc=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        )
        for (re in regexes) {
            val url = re.find(art)?.groupValues?.get(1)?.trim().orEmpty()
            if (url.isNotEmpty() && !url.startsWith("data:")) return decodeEntities(url)
        }
        return ""
    }

    private fun pickRawTitle(art: String, linkInner: String): String {
        val candidates = ArrayList<String>()
        Regex("""<h3[^>]*>([\s\S]*?)</h3>""", RegexOption.IGNORE_CASE)
            .find(art)?.groupValues?.get(1)?.let { candidates.add(stripTags(it)) }
        Regex("""<img\b[^>]*\balt=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(art)?.groupValues?.get(1)?.let { candidates.add(decodeEntities(it)) }
        Regex("""\btitle=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(art)?.groupValues?.get(1)?.let { candidates.add(decodeEntities(it)) }
        val linkText = stripTags(linkInner.replace(Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE), " "))
        if (linkText.isNotEmpty()) candidates.add(decodeEntities(linkText))
        return candidates.map { stripTags(it) }.firstOrNull { it.length > 3 } ?: "Highlight Bóng đá"
    }

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
}
