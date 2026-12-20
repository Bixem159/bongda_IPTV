package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.ProviderSourceRef
import com.iptv.bongda.tv.model.SportType
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Merges duplicate live/upcoming matches across multiple providers into a single
 * match-first card whose [FootballItem.mergedSources] holds all contributing providers.
 */
object MatchMerger {

    private val PROVIDER_PRIORITY = mapOf(
        "vsc" to 10,
        "vua san co tv" to 15,
        "vua san co" to 15,
        "socolive" to 20,
        "colatv" to 30,
        "cola tv" to 30,
        "s8 tv" to 35,
        "s8tv" to 35,
        "gio vang tv" to 40,
        "gio vang" to 40,
        "xoi gac tv" to 45,
        "xoi gac" to 45,
        "sut bong tv" to 50,
        "sut bong" to 50,
        "nem bien tv" to 55,
        "nem bien" to 55,
        "ga vang 33 tv" to 60,
        "ga vang 333" to 60,
        "chuoi chien tv" to 65,
        "chuoi chien" to 65,
        "pha lang tv" to 70,
        "pha lang" to 70,
        "antlive tv" to 75,
        "antlive" to 75,
        "ga vang 24h" to 80,
        "xoi lac tv" to 85,
        "xoi lac" to 90
    )

    private val CLUB_NOISE_TOKENS = setOf(
        "fc", "sc", "sfc", "cf", "ac", "as", "afc", "fk", "sk", "sv", "cd", "ud", "sd",
        "clb", "club", "sports", "de", "da", "do", "dos", "das", "del", "la", "le", "the", "of"
    )

    private val GENERIC_ONLY_TOKENS = setOf(
        "united", "city", "real", "inter", "sport", "sporting", "athletic", "atletico", "state", "town"
    )

    private val WOMEN_TOKENS = setOf(
        "w", "women", "woman", "nu", "femenino", "feminin", "ladies", "frauen", "feminino"
    )

    private val AGE_REGEX = Regex("^u(1[5-9]|2[0-3])$")
    private val RESERVE_TOKENS = setOf("ii", "iii", "reserves", "reserve")
    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val PUNCT_REGEX = Regex("[^a-z0-9]+")
    private val SPACE_REGEX = Regex("\\s+")

    data class NormalizedTeam(
        val key: String,
        val tokens: Set<String>,
        val isWomen: Boolean,
        val ageTag: String,
        val reserveTag: String
    )

    private data class MatchCandidate(
        val item: FootballItem,
        val home: NormalizedTeam,
        val away: NormalizedTeam,
        val hasTeams: Boolean
    )

    fun providerPriority(provider: String): Int {
        val norm = stripAccents(provider)
        return PROVIDER_PRIORITY[norm] ?: 100
    }

    fun stripAccents(raw: String): String {
        val replaced = raw.lowercase(Locale.ROOT)
            .replace('đ', 'd')
            .replace('Đ', 'd')
        val nfd = Normalizer.normalize(replaced, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(nfd, "").trim()
    }

    fun normalizeTeam(raw: String): NormalizedTeam {
        val clean = stripAccents(raw)
            .replace(Regex("""\(\s*w\s*\)"""), " women ")
            .replace(Regex("""\(\s*nu\s*\)"""), " women ")
            .replace(PUNCT_REGEX, " ")
            .trim()
        if (clean.isEmpty()) {
            return NormalizedTeam("", emptySet(), isWomen = false, ageTag = "", reserveTag = "")
        }

        val rawParts = clean.split(SPACE_REGEX).filter { it.isNotEmpty() }
        var isWomen = false
        var ageTag = ""
        var reserveTag = ""
        val core = ArrayList<String>(rawParts.size)

        for ((idx, rawTok) in rawParts.withIndex()) {
            val tok = when (rawTok) {
                "utd" -> "united"
                "cc" -> "central coast"
                "st" -> "saint"
                "mt" -> "mount"
                else -> rawTok
            }
            for (part in tok.split(" ")) {
                when {
                    part in WOMEN_TOKENS -> {
                        // Treat standalone single letter "w" only as women marker if not first word
                        if (part != "w" || idx > 0) {
                            isWomen = true
                        } else {
                            core.add(part)
                        }
                    }
                    AGE_REGEX.matches(part) -> ageTag = part
                    part in RESERVE_TOKENS -> reserveTag = part
                    part == "b" && idx == rawParts.lastIndex && rawParts.size >= 2 -> reserveTag = "b"
                    part in CLUB_NOISE_TOKENS -> Unit
                    else -> core.add(part)
                }
            }
        }

        val finalTokens = core.ifEmpty { rawParts }.toSet()
        return NormalizedTeam(
            key = core.ifEmpty { rawParts }.joinToString(" "),
            tokens = finalTokens,
            isWomen = isWomen,
            ageTag = ageTag,
            reserveTag = reserveTag
        )
    }

    fun teamsMatch(a: NormalizedTeam, b: NormalizedTeam): Boolean {
        if (a.key.isEmpty() || b.key.isEmpty()) return false
        if (a.isWomen != b.isWomen) return false
        if (a.ageTag != b.ageTag) return false
        if (a.reserveTag != b.reserveTag) return false

        if (a.key == b.key) return true

        val shorter = if (a.tokens.size <= b.tokens.size) a.tokens else b.tokens
        val longer = if (a.tokens.size <= b.tokens.size) b.tokens else a.tokens
        if (shorter.isEmpty()) return false

        // Avoid matching on a single generic word like "united" or "city"
        val meaningfulShorter = shorter.filter { it !in GENERIC_ONLY_TOKENS }
        if (meaningfulShorter.isEmpty()) return false

        val matchedCount = shorter.count { sTok ->
            sTok in longer || (sTok.length >= 4 && longer.any { lTok ->
                lTok.length >= 4 && (lTok.startsWith(sTok) || sTok.startsWith(lTok))
            })
        }

        // Exact subset match (e.g., "Grulla Morioka" vs "Iwate Grulla Morioka", "Sydney" vs "Sydney Women")
        if (matchedCount == shorter.size) {
            return true
        }

        // For longer team names (3+ tokens), tolerate 1 extra/different descriptor token
        if (shorter.size >= 3 && matchedCount >= shorter.size - 1 && (matchedCount.toDouble() / longer.size) >= 0.65) {
            return true
        }

        // Single-word prefix/typo tolerance when long & specific (e.g. "barca" / "barcelona" handled above via startsWith)
        if (shorter.size == 1 && longer.size == 1) {
            val s = shorter.first()
            val l = longer.first()
            if (s.length >= 5 && l.length >= 5 && (s.startsWith(l.take(5)) || l.startsWith(s.take(5)))) {
                return true
            }
        }

        return false
    }

    private fun timeCompatible(a: FootballItem, b: FootballItem): Boolean {
        if (a.startTimeEpochSec <= 0L || b.startTimeEpochSec <= 0L) {
            return a.isLive && b.isLive
        }
        val diff = abs(a.startTimeEpochSec - b.startTimeEpochSec)
        if (diff <= 20L * 60L) return true
        // Live matches may have slightly drifted kickoff times across scrapers
        if (a.isLive && b.isLive && diff <= 90L * 60L) return true
        return false
    }

    private fun sameMatch(a: MatchCandidate, b: MatchCandidate): Boolean {
        if (a.item.sport != b.item.sport) return false
        if (a.item.type == "highlight" || b.item.type == "highlight") return false
        if (!a.hasTeams || !b.hasTeams) return false
        if (!timeCompatible(a.item, b.item)) return false

        val direct = teamsMatch(a.home, b.home) && teamsMatch(a.away, b.away)
        if (direct) return true
        return teamsMatch(a.home, b.away) && teamsMatch(a.away, b.home)
    }

    fun merge(items: List<FootballItem>): List<FootballItem> {
        if (items.size <= 1) return items

        // Partition highlights out untouched
        val liveOrUpcoming = ArrayList<FootballItem>()
        val others = ArrayList<FootballItem>()
        for (item in items) {
            if (item.type == "highlight") others.add(item)
            else liveOrUpcoming.add(item)
        }

        val clusters = ArrayList<MutableList<MatchCandidate>>()
        val candidates = liveOrUpcoming.map { item ->
            var h = item.homeTeam
            var a = item.awayTeam
            if (h.isBlank() || a.isBlank()) {
                val parts = item.title.split(Regex("\\s+vs\\.?\\s+", RegexOption.IGNORE_CASE))
                if (parts.size == 2) {
                    if (h.isBlank()) h = parts[0].trim()
                    if (a.isBlank()) a = parts[1].trim()
                }
            }
            val nh = normalizeTeam(h)
            val na = normalizeTeam(a)
            MatchCandidate(
                item = item,
                home = nh,
                away = na,
                hasTeams = nh.key.isNotEmpty() && na.key.isNotEmpty()
            )
        }

        for (cand in candidates) {
            val matchCluster = if (cand.hasTeams) {
                clusters.firstOrNull { cluster -> cluster.any { sameMatch(it, cand) } }
            } else {
                null
            }
            if (matchCluster != null) {
                matchCluster.add(cand)
            } else {
                clusters.add(mutableListOf(cand))
            }
        }

        val merged = clusters.map { cluster -> buildMergedItem(cluster.map { it.item }) }
        return merged + others
    }

    private fun buildMergedItem(group: List<FootballItem>): FootballItem {
        val expandedSources = ArrayList<ProviderSourceRef>()
        val seenKeys = HashSet<String>()
        for (item in group) {
            for (src in item.effectiveSources) {
                val dedupKey = "${stripAccents(src.provider)}|${src.id}|${src.target}"
                if (seenKeys.add(dedupKey)) {
                    expandedSources.add(src)
                }
            }
        }

        val sortedSources = expandedSources.sortedWith(
            compareBy<ProviderSourceRef>(
                { providerPriority(it.provider) },
                { if (it.directStreams.isNotEmpty()) 0 else 1 },
                { it.provider.lowercase(Locale.ROOT) }
            )
        )

        val sortedItems = group.sortedWith(
            compareBy<FootballItem>(
                { if (it.isLive) 0 else 1 },
                { providerPriority(it.provider) },
                { if (it.directStreams.isNotEmpty()) 0 else 1 }
            )
        )

        if (group.size == 1) {
            val single = group.first()
            return if (single.mergedSources.isEmpty()) single else single.copy(mergedSources = sortedSources)
        }

        val primary = sortedItems.first()
        val isLive = group.any { it.isLive }
        val genericLeagues = setOf("bong da", "bong ro", "bong chuyen", "tennis", "e-sports", "esports", "khac")
        val bestLeague = sortedItems
            .map { it.league.trim() }
            .firstOrNull { it.isNotEmpty() && stripAccents(it) !in genericLeagues }
            ?: primary.league

        val bestScore = sortedItems
            .filter { it.isLive && it.scoreText.isNotBlank() }
            .firstOrNull { it.scoreText != "0-0" }?.scoreText
            ?: sortedItems.firstOrNull { it.isLive && it.scoreText.isNotBlank() }?.scoreText
            ?: primary.scoreText

        val bestStatus = sortedItems
            .map { it.statusLabel.trim() }
            .firstOrNull { it.isNotEmpty() && !it.equals("LIVE", ignoreCase = true) }
            ?: if (isLive) "LIVE" else ""

        val bestHomeLogo = sortedItems.firstOrNull { it.homeLogo.isNotBlank() }?.homeLogo.orEmpty()
        val bestAwayLogo = sortedItems.firstOrNull { it.awayLogo.isNotBlank() }?.awayLogo.orEmpty()
        val bestPoster = sortedItems.firstOrNull { it.poster.isNotBlank() }?.poster.orEmpty()
        val bestStart = sortedItems.filter { it.startTimeEpochSec > 0L }.minOfOrNull { it.startTimeEpochSec } ?: 0L

        // Merge distinct commentator names cleanly
        val blvNames = LinkedHashSet<String>()
        for (item in sortedItems) {
            if (item.commentator.isNotBlank()) {
                item.commentator
                    .replace(Regex("""\s*\(\+\d+\)$"""), "")
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { blvNames.add(it) }
            }
        }
        val commentatorSummary = when {
            blvNames.isEmpty() -> ""
            blvNames.size <= 3 -> blvNames.joinToString(", ")
            else -> "${blvNames.take(3).joinToString(", ")} (+${blvNames.size - 3})"
        }

        val primarySrc = sortedSources.first()
        return primary.copy(
            id = primarySrc.id,
            provider = primarySrc.provider,
            target = primarySrc.target,
            directStreams = primarySrc.directStreams,
            altTargets = primarySrc.altTargets,
            league = bestLeague,
            commentator = commentatorSummary,
            homeLogo = bestHomeLogo,
            awayLogo = bestAwayLogo,
            poster = bestPoster.ifEmpty { bestHomeLogo.ifEmpty { bestAwayLogo } },
            startTimeEpochSec = bestStart,
            isLive = isLive,
            statusLabel = bestStatus,
            scoreText = bestScore,
            sport = primary.sport.ifEmpty { SportType.FOOTBALL.id },
            mergedSources = sortedSources
        )
    }

    fun detectSportFromText(raw: String): String {
        val s = stripAccents(raw)
        return when {
            s.contains("basketball") || s.contains("bong ro") || s.contains("nba") || s.contains("nbl") || s.contains("kbl") ->
                SportType.BASKETBALL.id
            s.contains("volleyball") || s.contains("bong chuyen") ->
                SportType.VOLLEYBALL.id
            s.contains("tennis") || s.contains("quan vot") || s.contains("atp") || s.contains("wta") ->
                SportType.TENNIS.id
            s.contains("esport") || s.contains("e-sport") || s.contains("lmht") || s.contains("lol") ||
                s.contains("dota") || s.contains("csgo") || s.contains("cs2") || s.contains("cs:go") ||
                s.contains("valorant") || s.contains("lien quan") ->
                SportType.ESPORTS.id
            s.contains("football") || s.contains("soccer") || s.contains("bong da") ->
                SportType.FOOTBALL.id
            else -> SportType.OTHER.id
        }
    }
}
