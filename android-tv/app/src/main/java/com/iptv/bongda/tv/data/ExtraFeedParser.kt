package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import com.iptv.bongda.tv.model.StreamOption
import org.json.JSONArray
import org.json.JSONObject

object ExtraFeedParser {

    private val attrRegex = Regex("""(\w[\w-]*)="([^"]*)"""")

    fun detectStreamType(url: String): String = when {
        url.contains(".mpd", ignoreCase = true) -> "dash"
        url.contains(".flv", ignoreCase = true) -> "flv"
        url.contains(".mp4", ignoreCase = true) -> "mp4"
        else -> "hls"
    }

    fun parseM3u(feedName: String, text: String): List<FootballItem> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<FootballItem>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                val attrs = HashMap<String, String>()
                for (m in attrRegex.findAll(line)) {
                    attrs[m.groupValues[1]] = m.groupValues[2]
                }
                val title = line.substringAfterLast(",", "").trim()
                    .ifEmpty { attrs["tvg-name"].orEmpty() }
                    .ifEmpty { "Trận đấu" }
                val group = attrs["group-title"].orEmpty().ifEmpty { feedName }
                val logo = attrs["tvg-logo"].orEmpty()

                val headers = HashMap<String, String>()
                var streamUrl = ""
                var j = i + 1
                while (j < lines.size && !lines[j].startsWith("#EXTINF", ignoreCase = true)) {
                    val next = lines[j]
                    when {
                        next.startsWith("#EXTVLCOPT:http-user-agent=", ignoreCase = true) -> {
                            headers["User-Agent"] = next.substringAfter("http-user-agent=", "").trim()
                        }
                        next.startsWith("#EXTVLCOPT:http-referrer=", ignoreCase = true) -> {
                            headers["Referer"] = next.substringAfter("http-referrer=", "").trim()
                        }
                        next.startsWith("http://", ignoreCase = true) || next.startsWith("https://", ignoreCase = true) -> {
                            streamUrl = next
                        }
                    }
                    j++
                }
                if (streamUrl.isNotEmpty()) {
                    val isHighlight = group.contains("highlight", ignoreCase = true)
                    val detectedSport = MatchMerger.detectSportFromText("$group $title")
                        .takeIf { it != SportType.OTHER.id } ?: SportType.FOOTBALL.id
                    val streamOpt = StreamOption(
                        label = detectStreamType(streamUrl).uppercase(),
                        url = streamUrl,
                        type = detectStreamType(streamUrl),
                        headers = headers
                    )
                    out.add(
                        FootballItem(
                            id = "extra:${feedName.hashCode()}:${out.size}",
                            provider = feedName,
                            type = if (isHighlight) "highlight" else "live",
                            title = title,
                            league = group,
                            commentator = "",
                            homeTeam = "",
                            awayTeam = "",
                            homeLogo = "",
                            awayLogo = "",
                            poster = logo,
                            startTimeEpochSec = 0L,
                            isLive = !isHighlight,
                            target = streamUrl,
                            directStreams = listOf(streamOpt),
                            sport = detectedSport
                        )
                    )
                }
                i = j
            } else {
                i++
            }
        }
        return out
    }

    fun parseJsonFeed(feedName: String, text: String): List<FootballItem> {
        val trimmed = text.trim()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val obj = JSONObject(trimmed)
            val combined = JSONArray()
            for (key in listOf("matches", "highlights", "items", "data")) {
                val sub = obj.optJSONArray(key) ?: continue
                for (k in 0 until sub.length()) combined.put(sub.get(k))
            }
            combined
        }

        val out = ArrayList<FootballItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val streams = parseStreamArray(o.optJSONArray("streams"))
            val fallbackUrl = o.optString("url").trim()
            val finalStreams = if (streams.isNotEmpty()) {
                streams
            } else if (fallbackUrl.startsWith("http")) {
                listOf(StreamOption("Server 1", fallbackUrl, detectStreamType(fallbackUrl)))
            } else {
                emptyList()
            }
            val target = o.optString("target").ifEmpty { fallbackUrl }
            if (finalStreams.isEmpty() && target.isEmpty()) continue

            val explicitSport = o.optString("sport").trim()
            val league = o.optString("league", feedName)
            val title = o.optString("title", "Trận đấu")
            val sport = if (explicitSport.isNotEmpty()) {
                SportType.fromId(explicitSport).id
            } else {
                MatchMerger.detectSportFromText("$league $title")
                    .takeIf { it != SportType.OTHER.id } ?: SportType.FOOTBALL.id
            }
            out.add(
                FootballItem(
                    id = o.optString("id").ifEmpty { "extra:${feedName.hashCode()}:$i" },
                    provider = o.optString("provider").ifEmpty { feedName },
                    type = o.optString("type", "live"),
                    title = title,
                    league = league,
                    commentator = o.optString("commentator"),
                    homeTeam = o.optString("homeTeam"),
                    awayTeam = o.optString("awayTeam"),
                    homeLogo = o.optString("homeLogo"),
                    awayLogo = o.optString("awayLogo"),
                    poster = o.optString("poster"),
                    startTimeEpochSec = o.optLong("startTimeEpochSec", 0L),
                    isLive = o.optBoolean("isLive", false),
                    target = target,
                    directStreams = finalStreams,
                    sport = sport
                )
            )
        }
        return out
    }

    private fun parseStreamArray(arr: JSONArray?): List<StreamOption> {
        if (arr == null) return emptyList()
        val list = ArrayList<StreamOption>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url").trim()
            if (!u.startsWith("http")) continue
            val hdrObj = o.optJSONObject("headers")
            val headers = HashMap<String, String>()
            hdrObj?.keys()?.forEach { k -> headers[k] = hdrObj.optString(k) }
            list.add(
                StreamOption(
                    label = o.optString("label", "Server ${i + 1}"),
                    url = u,
                    type = o.optString("type", detectStreamType(u)),
                    headers = headers
                )
            )
        }
        return list
    }
}
