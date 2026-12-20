package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import com.iptv.bongda.tv.model.StreamOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parser for the CoLaTv public match API:
 * GET https://api.colatv88xd.cc/api/matches?t=<millis>
 *
 * Response: { code, status, data: { "<slug>": { ...match } } }
 * sportId == 1 is football; matchStatus == 2 is live.
 */
object CoLaTvParser {

    fun parseMatches(jsonText: String, footballOnly: Boolean = true): List<FootballItem> {
        val root = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            return emptyList()
        }
        val data = root.opt("data") ?: return emptyList()
        val entries = ArrayList<JSONObject>()
        when (data) {
            is JSONObject -> {
                val keys = data.keys()
                while (keys.hasNext()) {
                    data.optJSONObject(keys.next())?.let { entries.add(it) }
                }
            }
            is JSONArray -> {
                for (i in 0 until data.length()) {
                    data.optJSONObject(i)?.let { entries.add(it) }
                }
            }
        }
        return entries.mapNotNull { match ->
            val sport = mapSport(match)
            if (footballOnly && sport != SportType.FOOTBALL.id) return@mapNotNull null
            if (!footballOnly && sport == SportType.OTHER.id) return@mapNotNull null
            toItem(match, sport)
        }
    }

    private fun mapSport(match: JSONObject): String {
        val sportId = match.optInt("sportId", match.optInt("sport_id", 0))
        return when (sportId) {
            1 -> SportType.FOOTBALL.id
            2 -> SportType.BASKETBALL.id
            3 -> SportType.TENNIS.id
            4 -> SportType.VOLLEYBALL.id
            else -> {
                val comp = match.optString("competitionName")
                    .ifEmpty { match.optJSONObject("competition")?.optString("name").orEmpty() }
                MatchMerger.detectSportFromText(comp)
            }
        }
    }

    private fun scoreValue(value: Any?): Int = when (value) {
        is JSONArray -> value.optInt(0, 0)
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }

    private fun extractStreams(match: JSONObject): List<StreamOption> {
        val streams = ArrayList<StreamOption>()
        val seen = HashSet<String>()
        fun push(label: String, rawUrl: String) {
            val url = rawUrl.trim()
            if (!url.startsWith("http") || !seen.add(url)) return
            val type = if (url.contains(".flv", ignoreCase = true)) "flv" else "hls"
            streams.add(StreamOption(label, url, type))
        }

        push("HLS", match.optString("videoUrl").ifEmpty { match.optString("video_url") })

        val anchors = match.optJSONArray("anchorAppointmentVoList")
        if (anchors != null) {
            for (i in 0 until anchors.length()) {
                val anchor = anchors.optJSONObject(i) ?: continue
                val name = anchor.optString("nickName").trim().ifEmpty { "BLV" }
                push("$name (FLV)", anchor.optString("playStreamAddress"))
                push("$name (HLS)", anchor.optString("playStreamAddress2"))
                val servers = anchor.optJSONArray("servers")
                if (servers != null) {
                    for (j in 0 until servers.length()) {
                        push("$name (HLS ${j + 1})", servers.optString(j))
                    }
                }
            }
        }
        return streams
    }

    private fun toItem(match: JSONObject, sport: String): FootballItem? {
        val matchId = match.optString("matchId").trim().ifEmpty { match.optString("match_id").trim() }
        if (matchId.isEmpty()) return null

        val sportLabel = SportType.fromId(sport).label
        val homeObj = match.optJSONObject("home_team")
        val awayObj = match.optJSONObject("away_team")
        val leagueObj = match.optJSONObject("competition")
        val home = match.optString("homeTeamName").trim().ifEmpty { homeObj?.optString("name").orEmpty().trim() }
        val away = match.optString("awayTeamName").trim().ifEmpty { awayObj?.optString("name").orEmpty().trim() }
        val homeLogo = match.optString("homeTeamLogo").ifEmpty { homeObj?.optString("logo").orEmpty() }
        val awayLogo = match.optString("awayTeamLogo").ifEmpty { awayObj?.optString("logo").orEmpty() }
        val league = match.optString("competitionName").trim()
            .ifEmpty { leagueObj?.optString("name").orEmpty().trim() }
            .ifEmpty { sportLabel }

        val anchors = match.optJSONArray("anchorAppointmentVoList")
        val commentators = ArrayList<String>()
        if (anchors != null) {
            for (i in 0 until anchors.length()) {
                val a = anchors.optJSONObject(i) ?: continue
                val n = a.optString("nickName").trim()
                if (n.isNotEmpty() && n !in commentators) commentators.add(n)
            }
        }
        val commentator = when {
            commentators.isEmpty() -> ""
            commentators.size <= 3 -> commentators.joinToString(", ")
            else -> "${commentators.take(3).joinToString(", ")} (+${commentators.size - 3})"
        }

        val isLive = match.optInt("matchStatus", 0) == 2
        val rawTime = match.optLong("matchTime", 0L)
        val startTimeEpochSec = if (rawTime > 1_000_000_000_000L) rawTime / 1000L else rawTime

        return FootballItem(
            id = "colatv:$matchId",
            provider = "CoLaTv",
            type = "live",
            title = when {
                home.isNotEmpty() && away.isNotEmpty() -> "$home vs $away"
                home.isNotEmpty() -> home
                away.isNotEmpty() -> away
                else -> sportLabel
            },
            league = league,
            commentator = commentator,
            homeTeam = home,
            awayTeam = away,
            homeLogo = homeLogo,
            awayLogo = awayLogo,
            poster = homeLogo.ifEmpty { awayLogo },
            startTimeEpochSec = startTimeEpochSec,
            isLive = isLive,
            target = matchId,
            directStreams = extractStreams(match),
            statusLabel = if (isLive) "LIVE" else "",
            scoreText = if (isLive) "${scoreValue(match.opt("homeScore"))}-${scoreValue(match.opt("awayScore"))}" else "",
            sport = sport
        )
    }
}
