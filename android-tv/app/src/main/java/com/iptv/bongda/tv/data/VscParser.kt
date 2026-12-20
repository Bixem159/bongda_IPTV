package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.StreamOption
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Parses matches and stream servers for https://vsc9.vip.
 *
 * VSC is a Next.js app: match data (including commentator streams) is embedded in the
 * HTML as React Server Component flight chunks pushed via self.__next_f.push([1,"..."]).
 */
object VscParser {

    fun parseMatches(html: String): List<FootballItem> {
        val rsc = extractRsc(html)
        if (rsc.isEmpty()) return emptyList()

        val best = LinkedHashMap<String, JSONObject>()
        val needle = "\"matchId\":\""
        var pos = 0
        while (true) {
            pos = rsc.indexOf(needle, pos)
            if (pos < 0) break
            val brace = rsc.lastIndexOf('{', pos)
            if (brace >= 0) {
                val end = findBalanced(rsc, brace, '{', '}')
                if (end > brace) {
                    try {
                        val obj = JSONObject(rsc.substring(brace, end + 1))
                        if (isValidMatch(obj)) {
                            val id = obj.optString("matchId")
                            val prev = best[id]
                            if (prev == null || score(obj) > score(prev)) best[id] = obj
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            pos += needle.length
        }
        return best.values.mapNotNull { toItem(it) }
    }

    private fun extractRsc(html: String): String {
        val marker = "self.__next_f.push("
        val sb = StringBuilder()
        var idx = 0
        while (true) {
            idx = html.indexOf(marker, idx)
            if (idx < 0) break
            val start = idx + marker.length
            if (start >= html.length || html[start] != '[') {
                idx = start
                continue
            }
            val end = findBalanced(html, start, '[', ']')
            if (end < 0) break
            try {
                val arr = JSONArray(html.substring(start, end + 1))
                val chunk = arr.optString(1)
                if (chunk.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(chunk)
                }
            } catch (_: Exception) {
            }
            idx = end + 1
        }
        return sb.toString()
    }

    private fun findBalanced(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun isValidMatch(o: JSONObject): Boolean {
        val home = o.optJSONObject("home") ?: return false
        val away = o.optJSONObject("away") ?: return false
        if (o.optString("matchId").isBlank()) return false
        if (home.optString("name").isBlank() || away.optString("name").isBlank()) return false
        return o.optLong("matchTime", 0L) > 0L ||
            (o.optString("date").isNotBlank() && o.optString("time").isNotBlank())
    }

    private fun score(o: JSONObject): Int {
        val lives = o.optJSONArray("lives")?.length() ?: 0
        val league = if (o.optJSONObject("league")?.optString("name").orEmpty().isNotBlank()) 10 else 0
        return lives * 100 + league + o.length()
    }

    private fun toItem(o: JSONObject): FootballItem? {
        val matchId = o.optString("matchId").trim()
        if (matchId.isEmpty()) return null
        val homeObj = o.optJSONObject("home") ?: return null
        val awayObj = o.optJSONObject("away") ?: return null
        val home = homeObj.optString("name").trim()
        val away = awayObj.optString("name").trim()
        val homeLogo = homeObj.optString("logo")
        val awayLogo = awayObj.optString("logo")

        val league = o.optJSONObject("league")?.optString("name")?.trim().orEmpty().ifEmpty { "Bóng đá" }
        val statusCode = o.optInt("status", 0)
        val isLive = statusCode in 2..4
        val minutes = o.optInt("currentMinutes", 0)
        val statusLabel = if (isLive) {
            if (minutes > 0) "$minutes'" else "LIVE"
        } else ""

        val streams = ArrayList<StreamOption>()
        val seenUrls = HashSet<String>()
        val commentatorNames = ArrayList<String>()
        val lives = o.optJSONArray("lives")
        if (lives != null) {
            for (i in 0 until lives.length()) {
                val live = lives.optJSONObject(i) ?: continue
                val name = live.optString("commentator").trim()
                    .ifEmpty { live.optString("commentatorSource").trim() }
                    .ifEmpty { "VSC" }
                val source = live.optString("commentatorSource").trim()
                if (name !in commentatorNames) commentatorNames.add(name)
                val baseLabel = if (source.isNotEmpty() && !name.contains(source, ignoreCase = true)) {
                    "$name ($source)"
                } else {
                    name
                }
                val candidates = listOf(
                    "" to live.optString("link").trim(),
                    " HLS" to live.optString("linkHls").trim(),
                    " FLV" to live.optString("linkFlv").trim()
                )
                for ((suffix, url) in candidates) {
                    if (!url.startsWith("http") || !seenUrls.add(url)) continue
                    val type = if (url.contains(".flv", ignoreCase = true)) "flv" else "hls"
                    streams.add(StreamOption("$baseLabel$suffix", url, type))
                }
            }
        }

        val commentator = when {
            commentatorNames.isEmpty() -> ""
            commentatorNames.size <= 3 -> commentatorNames.joinToString(", ")
            else -> "${commentatorNames.take(3).joinToString(", ")} (+${commentatorNames.size - 3})"
        }
        val scoreText = if (isLive) "${o.optInt("homeScores", 0)}-${o.optInt("awayScores", 0)}" else ""

        return FootballItem(
            id = "vsc:$matchId",
            provider = "VSC",
            type = "live",
            title = when {
                home.isNotEmpty() && away.isNotEmpty() -> "$home vs $away"
                home.isNotEmpty() -> home
                away.isNotEmpty() -> away
                else -> "Bóng đá"
            },
            league = league,
            commentator = commentator,
            homeTeam = home,
            awayTeam = away,
            homeLogo = homeLogo,
            awayLogo = awayLogo,
            poster = homeLogo.ifEmpty { awayLogo },
            startTimeEpochSec = kickoffEpochSec(o),
            isLive = isLive,
            target = matchId,
            directStreams = streams,
            statusLabel = statusLabel,
            scoreText = scoreText
        )
    }

    private fun kickoffEpochSec(o: JSONObject): Long {
        val mt = o.optLong("matchTime", 0L)
        if (mt > 0L) return mt
        val date = o.optString("date").trim()
        val time = o.optString("time").trim()
        if (date.isEmpty() || time.isEmpty()) return 0L
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
            }
            (sdf.parse("$date $time")?.time ?: 0L) / 1000L
        } catch (_: Exception) {
            0L
        }
    }
}
