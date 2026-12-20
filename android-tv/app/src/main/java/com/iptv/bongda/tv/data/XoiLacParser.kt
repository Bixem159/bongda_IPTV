package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.AltSourceTarget
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone

object XoiLacParser {

    private val UPPER_TOKENS = setOf(
        "FC", "SC", "SFC", "CF", "AC", "AS", "AFC", "FK", "SK", "SV", "CD", "UD", "SD",
        "NK", "GNK", "CSKA", "PSV", "PAOK", "AEK", "QPR", "NWU", "PSG", "RB", "PT",
        "BFB", "NPU", "SP", "SBT", "UTD", "AIK", "IFK", "HJK", "B36", "F91",
        "U17", "U18", "U19", "U20", "U21", "U22", "U23", "II", "III", "CAHN", "HAGL"
    )

    private val LOWER_CONNECTORS = setOf(
        "de", "da", "do", "dos", "das", "del", "la", "le", "van", "von", "der", "den",
        "and", "of", "the", "et", "al", "el"
    )

    private val ITEM_SPLIT_REGEX = Regex(
        """<div\b[^>]*class=["'][^"']*\bgrid-matches__item\b""",
        RegexOption.IGNORE_CASE
    )
    private val END_BOUNDARY_REGEX = Regex(
        """btn-loadmore|tab-pane|id=["']basketball["']|id=["']tennis["']|id=["']volleyball["']""",
        RegexOption.IGNORE_CASE
    )
    private val HREF_REGEX = Regex("""href=["']([^"']*/truc-tiep/[^"']+)["']""", RegexOption.IGNORE_CASE)
    private val LEAGUE_REGEX = Regex(
        """grid-match__league[\s\S]*?<span\b[^>]*>([\s\S]*?)</span>""",
        RegexOption.IGNORE_CASE
    )
    private val LEAGUE_ATTR_REGEX = Regex(
        """grid-match__league[\s\S]*?data-attr=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val HOME_NAME_REGEX = Regex(
        """grid-match__team--home-name[^>]*>([\s\S]*?)</div>""",
        RegexOption.IGNORE_CASE
    )
    private val AWAY_NAME_REGEX = Regex(
        """grid-match__team--away-name[^>]*>([\s\S]*?)</div>""",
        RegexOption.IGNORE_CASE
    )
    private val HOME_LOGO_REGEX = Regex(
        """team-logo-group-home-logo[\s\S]*?<img\b[^>]*?(?:data-src|src)=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val AWAY_LOGO_REGEX = Regex(
        """team-logo-group-away-logo[\s\S]*?<img\b[^>]*?(?:data-src|src)=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val BLV_ANCHOR_REGEX = Regex(
        """<a\b([^>]*\bcommentator\b[^>]*)>[\s\S]*?<span[^>]*>([\s\S]*?)</span>""",
        RegexOption.IGNORE_CASE
    )
    private val ATTR_HREF_REGEX = Regex("""href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val RUNTIME_REGEX = Regex("""data-runtime=["']?(\d+)["']?""", RegexOption.IGNORE_CASE)
    private val STATUS_REGEX = Regex("""data-status=["']?(\d+)["']?""", RegexOption.IGNORE_CASE)
    private val SPORT_REGEX = Regex("""data-sport=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    fun extractFootballSportTime(html: String): String {
        val m = Regex("""var\s+sport_times\s*=\s*\{[^}]*"football"\s*:\s*"?(\d+)"?""").find(html)
        return m?.groupValues?.get(1).orEmpty()
    }

    fun parseFootballCards(
        html: String,
        origin: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxFutureSec: Long = 48L * 3600L
    ): List<FootballItem> = parseCards(html, origin, nowSec, maxFutureSec, footballOnly = true)

    fun parseAllCards(
        html: String,
        origin: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxFutureSec: Long = 48L * 3600L
    ): List<FootballItem> = parseCards(html, origin, nowSec, maxFutureSec, footballOnly = false)

    private fun detectCardSport(tagHeader: String): String? {
        val sportAttr = SPORT_REGEX.find(tagHeader)?.groupValues?.get(1).orEmpty().lowercase(Locale.ROOT)
        if (sportAttr.isNotEmpty()) {
            return when {
                sportAttr == "football" || sportAttr == "soccer" -> SportType.FOOTBALL.id
                sportAttr == "basketball" -> SportType.BASKETBALL.id
                sportAttr == "volleyball" -> SportType.VOLLEYBALL.id
                sportAttr == "tennis" -> SportType.TENNIS.id
                sportAttr.contains("esport") || sportAttr in setOf("lol", "dota2", "dota", "csgo", "cs2", "valorant") ->
                    SportType.ESPORTS.id
                else -> null
            }
        }
        val lowerHeader = tagHeader.lowercase(Locale.ROOT)
        return when {
            lowerHeader.contains("match-football-item") -> SportType.FOOTBALL.id
            lowerHeader.contains("match-basketball-item") -> SportType.BASKETBALL.id
            lowerHeader.contains("match-volleyball-item") -> SportType.VOLLEYBALL.id
            lowerHeader.contains("match-tennis-item") -> SportType.TENNIS.id
            lowerHeader.contains("match-esport") -> SportType.ESPORTS.id
            else -> null
        }
    }

    private fun parseCards(
        html: String,
        origin: String,
        nowSec: Long,
        maxFutureSec: Long,
        footballOnly: Boolean
    ): List<FootballItem> {
        val out = ArrayList<FootballItem>()
        val seen = HashSet<String>()

        for (rawChunk in ITEM_SPLIT_REGEX.split(html).drop(1)) {
            val tagHeader = rawChunk.substringBefore('>', "")
            val sport = detectCardSport(tagHeader) ?: continue
            if (footballOnly && sport != SportType.FOOTBALL.id) continue
            if (footballOnly && !tagHeader.contains("match-football-item", ignoreCase = true)) continue
            val boundaryMatch = END_BOUNDARY_REGEX.find(rawChunk)
            val block = if (boundaryMatch != null) rawChunk.substring(0, boundaryMatch.range.first) else rawChunk

            val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1) ?: continue
            val fullUrl = when {
                rawHref.startsWith("http") -> rawHref
                rawHref.startsWith("/") -> "$origin$rawHref"
                else -> "$origin/$rawHref"
            }
            if (!seen.add(fullUrl)) continue

            val statusCode = STATUS_REGEX.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            // Skip finished (8), postponed (9), interrupted (10), halved (11), cancelled (12)
            if (statusCode in 8..12) continue

            val runtimeSec = RUNTIME_REGEX.find(block)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val kickoff = if (runtimeSec > 0L) runtimeSec else extractKickoffEpochSec(fullUrl)
            if (kickoff > 0L && nowSec > kickoff + 10800L) continue
            if (kickoff > 0L && statusCode !in 2..7 && kickoff > nowSec + maxFutureSec) continue

            val statusLabel = when (statusCode) {
                2 -> "Hiệp 1"
                3 -> "HT"
                4 -> "Hiệp 2"
                5, 6 -> "Hiệp phụ"
                7 -> "Pen"
                else -> ""
            }
            val isLive = (statusCode in 2..7) ||
                (kickoff > 0L && nowSec in kickoff..(kickoff + 6900L))

            val sportLabel = SportType.fromId(sport).label
            val rawLeague = cleanText(LEAGUE_REGEX.find(block)?.groupValues?.get(1).orEmpty())
                .ifEmpty { cleanText(LEAGUE_ATTR_REGEX.find(block)?.groupValues?.get(1).orEmpty()) }
            val league = rawLeague.ifEmpty { sportLabel }

            var home = cleanText(HOME_NAME_REGEX.find(block)?.groupValues?.get(1).orEmpty())
            var away = cleanText(AWAY_NAME_REGEX.find(block)?.groupValues?.get(1).orEmpty())
            if (home.isEmpty() || away.isEmpty()) {
                val slugPair = extractTeamsFromSlug(fullUrl)
                if (home.isEmpty()) home = slugPair.first
                if (away.isEmpty()) away = slugPair.second
            }
            home = formatClubName(home)
            away = formatClubName(away)

            val title = if (home.isNotEmpty() && away.isNotEmpty()) {
                "$home vs $away"
            } else {
                home.ifEmpty { away }.ifEmpty { league }
            }

            val homeLogo = HOME_LOGO_REGEX.find(block)?.groupValues?.get(1).orEmpty()
            val awayLogo = AWAY_LOGO_REGEX.find(block)?.groupValues?.get(1).orEmpty()
            val blvSection = block
                .substringAfter("grid-match-item__footer-center", block)
                .substringBefore("grid-match-item__footer-right")
            val blvPairs = BLV_ANCHOR_REGEX.findAll(blvSection).mapNotNull { m ->
                val attrs = m.groupValues[1]
                if (attrs.contains("data-filter", ignoreCase = true)) return@mapNotNull null
                val name = cleanText(m.groupValues[2])
                if (name.isEmpty() || name.all { it.isDigit() }) return@mapNotNull null
                val linkHref = ATTR_HREF_REGEX.find(attrs)?.groupValues?.get(1).orEmpty()
                if (!linkHref.contains("/link/", ignoreCase = true)) return@mapNotNull null
                val linkUrl = when {
                    linkHref.startsWith("http") -> linkHref
                    linkHref.startsWith("/") -> "$origin$linkHref"
                    else -> "$origin/$linkHref"
                }
                AltSourceTarget(name, linkUrl)
            }.distinctBy { it.label + "|" + it.target }.toList()

            val blvNames = blvPairs.map { it.label }.distinct()
            val commentator = when {
                blvNames.isEmpty() -> ""
                blvNames.size <= 3 -> blvNames.joinToString(", ")
                else -> "${blvNames.take(3).joinToString(", ")} (+${blvNames.size - 3})"
            }

            val encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(fullUrl.toByteArray(Charsets.UTF_8))

            out.add(
                FootballItem(
                    id = "xoilac:$encoded",
                    provider = "Xôi Lạc",
                    type = "live",
                    title = title,
                    league = league,
                    commentator = commentator,
                    homeTeam = home,
                    awayTeam = away,
                    homeLogo = homeLogo,
                    awayLogo = awayLogo,
                    poster = homeLogo,
                    startTimeEpochSec = kickoff,
                    isLive = isLive,
                    target = fullUrl,
                    statusLabel = statusLabel,
                    altTargets = blvPairs,
                    sport = sport
                )
            )
        }
        return out
    }

    fun formatClubName(raw: String): String {
        val trimmed = raw.replace(Regex("\\s+"), " ").trim()
        if (trimmed.isEmpty()) return ""
        val words = trimmed.split(" ")
        val isAllLowerOrUpper = trimmed == trimmed.lowercase(Locale.ROOT) ||
            trimmed == trimmed.uppercase(Locale.ROOT)

        return words.mapIndexed { idx, token ->
            formatToken(token, idx == 0, isAllLowerOrUpper)
        }.joinToString(" ")
    }

    private fun formatToken(token: String, isFirst: Boolean, normalizeCase: Boolean): String {
        if (token.isEmpty()) return token
        // Handle hyphenated parts like "saint-etienne" or "mahasarakham-utd"
        if (token.contains("-")) {
            return token.split("-").mapIndexed { subIdx, part ->
                formatToken(part, isFirst && subIdx == 0, normalizeCase)
            }.joinToString("-")
        }
        val cleanUpper = token.uppercase(Locale.ROOT)
        if (cleanUpper in UPPER_TOKENS) return cleanUpper
        if (Regex("^U\\d{2}$", RegexOption.IGNORE_CASE).matches(token)) return cleanUpper

        val cleanLower = token.lowercase(Locale.ROOT)
        if (!isFirst && cleanLower in LOWER_CONNECTORS) {
            return if (normalizeCase) cleanLower else token
        }

        if (!normalizeCase) {
            // Preserve intentional mixed casing from official source (e.g., "Al Bukayriyah", "Jeddah Sports Club")
            return token
        }

        // Convert all-lower or all-upper word to Title Case
        val firstChar = token.substring(0, 1).uppercase(Locale.ROOT)
        val rest = if (token.length > 1) token.substring(1).lowercase(Locale.ROOT) else ""
        return firstChar + rest
    }

    private fun extractTeamsFromSlug(fullUrl: String): Pair<String, String> {
        val slugName = fullUrl
            .substringAfter("/truc-tiep/", "")
            .replace(Regex("-luc-\\d+.*$"), "")
            .replace(Regex("-ngay-\\d+.*$"), "")
            .replace('-', ' ')
            .trim()
        val vsParts = slugName.split(Regex("\\s+vs\\s+", RegexOption.IGNORE_CASE))
        return if (vsParts.size == 2) vsParts[0].trim() to vsParts[1].trim() else "" to ""
    }

    fun extractKickoffEpochSec(href: String): Long {
        val m = Regex("""(\d{2})-?(\d{2})-(?:ngay-)?(\d{2})-?(\d{2})-?(\d{4})""").find(href) ?: return 0L
        return try {
            val (hh, mm, dd, mo, yyyy) = m.destructured
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
            }
            (sdf.parse("$yyyy-$mo-$dd $hh:$mm")?.time ?: 0L) / 1000L
        } catch (_: Exception) {
            0L
        }
    }

    private fun cleanText(s: String): String = s
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("\\s+"), " ")
        .trim()
}
