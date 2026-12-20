package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import com.iptv.bongda.tv.model.StreamOption
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Parser for the multi-provider sports JSON feed (S8 TV, Giờ Vàng TV, Sút Bóng TV,
 * Xôi Gấc TV, Ném Biên TV, Chuối Chiên TV, Phá Làng TV, Gà Vàng 33 TV, Gà Vàng 24H,
 * AntLive TV, Vua Sân Cỏ TV, Cola TV, Xôi Lạc TV).
 *
 * Intentionally skips the `m3u-playlist` (TV channels) provider so this app stays
 * focused on live sports.
 */
object MultiFeedParser {

    private val vnTz: TimeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    private val SKIP_PROVIDER_IDS = setOf("m3u-playlist", "truyenhinh", "khoga")

    private val ISO_DATETIME_REGEX = Regex("""(\d{4})-(\d{2})-(\d{2})[T\s](\d{2}):(\d{2})(?::(\d{2}))?""")
    private val TIME_THEN_YMD_REGEX = Regex("""(\d{2}):(\d{2})(?::\d{2})?\s*[\s•\-]+\s*(\d{4})-(\d{2})-(\d{2})""")
    private val TIME_THEN_DMY_REGEX = Regex("""(\d{2}):(\d{2})(?::\d{2})?\s*(?:ngày\s*)?[•\-\s]*(\d{2})[/-](\d{2})(?:[/-](\d{4}))?""")
    private val DMY_THEN_TIME_REGEX = Regex("""(\d{2})[/-](\d{2})[/-](\d{4})\s*[\s•\-]+\s*(\d{2}):(\d{2})""")
    private val LIVE_GROUP_REGEX = Regex("""đang phát|trực tiếp""", RegexOption.IGNORE_CASE)

    fun parse(
        jsonText: String,
        disabledProviders: Set<String> = emptySet(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxFutureSec: Long = 48L * 3600L,
        maxUpcomingWithoutStreamPerProvider: Int = 40
    ): List<FootballItem> {
        val root = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            return emptyList()
        }
        val providers = root.optJSONArray("providers") ?: return emptyList()
        val disabledNorm = disabledProviders.map { MatchMerger.stripAccents(it) }.toSet()
        val out = ArrayList<FootballItem>()

        for (pIdx in 0 until providers.length()) {
            val prov = providers.optJSONObject(pIdx) ?: continue
            val provId = prov.optString("id").trim().lowercase(Locale.ROOT)
            val provName = prov.optString("name").trim().ifEmpty { provId }
            if (provId.isEmpty() || provId in SKIP_PROVIDER_IDS) continue
            if (provId in disabledNorm || MatchMerger.stripAccents(provName) in disabledNorm) continue

            val groups = prov.optJSONArray("groups") ?: continue
            val seenIds = HashSet<String>()
            var upcomingNoStreamCount = 0

            for (gIdx in 0 until groups.length()) {
                val group = groups.optJSONObject(gIdx) ?: continue
                val groupName = group.optString("name").trim()
                val isLiveGroup = LIVE_GROUP_REGEX.containsMatchIn(groupName)
                val list = group.optJSONArray("channels")
                    ?: group.optJSONArray("matches")
                    ?: group.optJSONArray("items")
                    ?: group.optJSONArray("events")
                    ?: continue

                for (i in 0 until list.length()) {
                    val obj = list.optJSONObject(i) ?: continue
                    val rawId = obj.optString("id").trim()
                    val title = obj.optString("name").trim()
                    if (title.isEmpty()) continue
                    val dedupKey = rawId.ifEmpty { title.lowercase(Locale.ROOT) }
                    if (!seenIds.add(dedupKey)) continue

                    val streams = extractStreams(obj)
                    val hasStreams = streams.isNotEmpty()
                    val rawIsLive = obj.optBoolean("is_live", false) || isLiveGroup
                    // Avoid polluting Đang Trực Tiếp with stale live flags that carry no playable stream URL.
                    val effectiveIsLive = rawIsLive && hasStreams

                    val subtitle = obj.optString("subtitle").trim()
                    val matchTime = obj.optString("match_time").trim()
                    val kickoffSec = parseKickoffEpochSec(subtitle, matchTime, nowSec)

                    if (!hasStreams) {
                        if (kickoffSec <= 0L) continue
                        if (kickoffSec < nowSec - 3L * 3600L) continue
                        if (kickoffSec > nowSec + maxFutureSec) continue
                        if (upcomingNoStreamCount >= maxUpcomingWithoutStreamPerProvider) continue
                        upcomingNoStreamCount++
                    } else if (!effectiveIsLive && kickoffSec > 0L) {
                        if (kickoffSec < nowSec - 3L * 3600L) continue
                        if (kickoffSec > nowSec + maxFutureSec) continue
                    }

                    val sport = mapSport(obj.optString("sport"), "$groupName $subtitle $title")
                    val sportLabel = SportType.fromId(sport).label
                    val league = extractLeague(subtitle, title, sportLabel)

                    var home = obj.optString("home_team").trim()
                    var away = obj.optString("away_team").trim()
                    if (home.isEmpty() || away.isEmpty()) {
                        val parts = title.split(Regex("\\s+vs\\.?\\s+", RegexOption.IGNORE_CASE))
                        if (parts.size == 2) {
                            if (home.isEmpty()) home = parts[0].trim()
                            if (away.isEmpty()) away = parts[1].trim()
                        }
                    }
                    val homeLogo = obj.optString("home_logo").trim()
                    val awayLogo = obj.optString("away_logo").trim()
                    val poster = homeLogo.ifEmpty {
                        obj.optJSONObject("image")?.optString("url").orEmpty().trim()
                    }.ifEmpty { awayLogo }

                    val commentator = extractCommentator(streams, subtitle)
                    val safeId = rawId.ifEmpty { "${dedupKey.hashCode()}" }

                    out.add(
                        FootballItem(
                            id = "kp:$provId:$safeId",
                            provider = provName,
                            type = "live",
                            title = title,
                            league = league,
                            commentator = commentator,
                            homeTeam = home,
                            awayTeam = away,
                            homeLogo = homeLogo,
                            awayLogo = awayLogo,
                            poster = poster,
                            startTimeEpochSec = kickoffSec,
                            isLive = effectiveIsLive,
                            target = "$provId:$safeId",
                            directStreams = streams,
                            statusLabel = if (effectiveIsLive) "LIVE" else "",
                            scoreText = "",
                            sport = sport
                        )
                    )
                }
            }
        }
        return out
    }

    private fun extractStreams(item: JSONObject): List<StreamOption> {
        val out = ArrayList<StreamOption>()
        val seenUrls = HashSet<String>()
        val sources = item.optJSONArray("sources") ?: return out

        for (sIdx in 0 until sources.length()) {
            val s = sources.optJSONObject(sIdx) ?: continue
            val contents = s.optJSONArray("contents") ?: continue
            for (cIdx in 0 until contents.length()) {
                val c = contents.optJSONObject(cIdx) ?: continue
                val streams = c.optJSONArray("streams") ?: continue
                for (stIdx in 0 until streams.length()) {
                    val st = streams.optJSONObject(stIdx) ?: continue
                    val remote = st.optJSONObject("remote_data") ?: continue
                    val url = remote.optString("url").trim()
                    if (!url.startsWith("http") || !seenUrls.add(url)) continue

                    val headers = HashMap<String, String>()
                    val hdrObj = remote.optJSONObject("headers")
                    if (hdrObj != null) {
                        val keys = hdrObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = hdrObj.optString(k).trim()
                            if (v.isNotEmpty()) headers[k] = v
                        }
                    }

                    val label = st.optString("name").trim().ifEmpty { "Server ${out.size + 1}" }
                    out.add(
                        StreamOption(
                            label = label,
                            url = url,
                            type = ExtraFeedParser.detectStreamType(url),
                            headers = headers
                        )
                    )
                }
            }
        }
        return out
    }

    private fun extractCommentator(streams: List<StreamOption>, subtitle: String): String {
        val names = LinkedHashSet<String>()
        for (st in streams) {
            val cleaned = st.label
                .replace(Regex("""\s*\((?:HD|SD|FLV|HLS|Full\s*HD|Server\s*\d+|HD\s*\d+)\)\s*$""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (cleaned.isNotEmpty() && !cleaned.matches(Regex("""^(?:Server|Link|Stream|Trực\s*Tiếp)\s*\d*$""", RegexOption.IGNORE_CASE))) {
                names.add(cleaned)
            }
        }
        if (names.isEmpty()) {
            val blvMatch = Regex("""BLV\s+[^•|]+""", RegexOption.IGNORE_CASE).find(subtitle)
            if (blvMatch != null) names.add(blvMatch.value.trim())
        }
        return when {
            names.isEmpty() -> ""
            names.size <= 3 -> names.joinToString(", ")
            else -> "${names.take(3).joinToString(", ")} (+${names.size - 3})"
        }
    }

    private fun extractLeague(subtitle: String, title: String, fallback: String): String {
        if (subtitle.isEmpty()) return fallback
        val firstPart = subtitle.substringBefore("•").trim()
        if (firstPart.isEmpty()) return fallback
        // Ignore subtitles that just repeat the match title or start with "Link Trực Tiếp" or a bare timestamp
        if (firstPart.startsWith("Link Trực Tiếp", ignoreCase = true)) return fallback
        if (firstPart.contains(" vs ", ignoreCase = true) && title.contains(" vs ", ignoreCase = true)) return fallback
        if (firstPart.matches(Regex("""^\d{2}:\d{2}.*"""))) return fallback
        if (firstPart.matches(Regex("""^\d{4}-\d{2}-\d{2}.*"""))) return fallback
        return firstPart
    }

    fun mapSport(rawSport: String, fallbackText: String): String {
        val s = MatchMerger.stripAccents(rawSport)
        return when {
            s == "football" || s == "soccer" -> SportType.FOOTBALL.id
            s == "basketball" -> SportType.BASKETBALL.id
            s == "volleyball" -> SportType.VOLLEYBALL.id
            s == "tennis" -> SportType.TENNIS.id
            s in setOf("esport", "esports", "lol", "dota", "dota2", "csgo", "cs2", "valorant") ->
                SportType.ESPORTS.id
            s.isNotEmpty() -> {
                val detected = MatchMerger.detectSportFromText(s)
                if (detected != SportType.OTHER.id) detected else SportType.OTHER.id
            }
            else -> MatchMerger.detectSportFromText(fallbackText)
                .takeIf { it != SportType.OTHER.id } ?: SportType.FOOTBALL.id
        }
    }

    fun parseKickoffEpochSec(subtitle: String, matchTime: String, nowSec: Long): Long {
        fun buildEpoch(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
            return try {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                    timeZone = vnTz
                    isLenient = false
                }
                val s = String.format(Locale.US, "%04d-%02d-%02d %02d:%02d:%02d", year, month, day, hour, minute, second)
                (sdf.parse(s)?.time ?: 0L) / 1000L
            } catch (_: Exception) {
                0L
            }
        }

        val currentYear = Calendar.getInstance(vnTz).apply {
            timeInMillis = nowSec * 1000L
        }.get(Calendar.YEAR)

        ISO_DATETIME_REGEX.find(subtitle)?.let { m ->
            val (y, mo, d, h, mi) = m.destructured
            val sec = m.groupValues[6].toIntOrNull() ?: 0
            return buildEpoch(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), sec)
        }
        TIME_THEN_YMD_REGEX.find(subtitle)?.let { m ->
            val (h, mi, y, mo, d) = m.destructured
            return buildEpoch(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt())
        }
        DMY_THEN_TIME_REGEX.find(subtitle)?.let { m ->
            val (d, mo, y, h, mi) = m.destructured
            return buildEpoch(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt())
        }
        TIME_THEN_DMY_REGEX.find(subtitle)?.let { m ->
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            val mo = m.groupValues[4].toInt()
            val y = m.groupValues[5].toIntOrNull() ?: currentYear
            return buildEpoch(y, mo, d, h, mi)
        }
        Regex("""^(\d{2}):(\d{2})$""").find(matchTime)?.let { m ->
            val cal = Calendar.getInstance(vnTz).apply {
                timeInMillis = nowSec * 1000L
                set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt())
                set(Calendar.MINUTE, m.groupValues[2].toInt())
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis / 1000L
        }
        return 0L
    }
}
