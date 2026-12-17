package com.iptv.bongda.tv.data

import android.util.Base64
import com.iptv.bongda.tv.model.AltSourceTarget
import com.iptv.bongda.tv.model.ExtraFeedConfig
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.RemoteConfig
import com.iptv.bongda.tv.model.StreamOption
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DirectProviders(private val client: OkHttpClient) {

    @Volatile
    private var activeSoCoBase = "https://json.vnres.co"

    @Volatile
    private var xoiLacHome = "https://xoilacz.vip"

    @Volatile
    private var onPlusBuildId: String? = null

    private suspend fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        callTimeoutSec: Long = 8L
    ): Pair<String, String> = suspendCancellableCoroutine { cont ->
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClientProvider.USER_AGENT)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val reqClient = if (callTimeoutSec > 0L) {
            client.newBuilder().callTimeout(callTimeoutSec, TimeUnit.SECONDS).build()
        } else {
            client
        }
        val call = reqClient.newCall(reqBuilder.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        if (cont.isActive) {
                            cont.resumeWithException(IllegalStateException("HTTP ${resp.code} for $url"))
                        }
                        return
                    }
                    val finalUrl = resp.request.url.toString()
                    val body = resp.body?.string().orEmpty()
                    if (cont.isActive) cont.resume(finalUrl to body)
                }
            }
        })
    }

    private suspend fun fetchFirstAvailable(
        urls: List<String>,
        callTimeoutSec: Long = 7L
    ): Pair<String, String> = coroutineScope {
        val unique = urls.distinct()
        if (unique.isEmpty()) throw IllegalStateException("No domain available")
        if (unique.size == 1) return@coroutineScope getText(unique.first(), callTimeoutSec = callTimeoutSec)

        // Race all candidate URLs concurrently; cancel slower ones as soon as the fastest succeeds
        val ch = Channel<Result<Pair<String, String>>>(unique.size)
        val jobs = unique.map { u ->
            launch {
                val res = runCatching { getText(u, callTimeoutSec = callTimeoutSec) }
                ch.trySend(res)
            }
        }
        var lastError: Throwable? = null
        try {
            repeat(unique.size) {
                val res = ch.receive()
                res.onSuccess { winner ->
                    jobs.forEach { it.cancel() }
                    return@coroutineScope winner
                }
                res.onFailure { err ->
                    lastError = err
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            ch.close()
        }
        throw lastError ?: IllegalStateException("No domain available")
    }

    // --- 1. SoCoLive ---
    suspend fun fetchSoCoLive(config: RemoteConfig): List<FootballItem> {
        val candidates = config.urlsFor("socolive").map { "$it/match_recommend.json?v=${System.currentTimeMillis()}" }
        val (finalUrl, text) = fetchFirstAvailable(candidates)
        URL(finalUrl).let { activeSoCoBase = "${it.protocol}://${it.host}" }

        val payload = parseJsonp(text)
        val matches = payload.optJSONObject("data")?.optJSONArray("matches") ?: return emptyList()
        val nowSec = System.currentTimeMillis() / 1000L
        val out = ArrayList<FootballItem>()

        for (i in 0 until matches.length()) {
            val m = matches.optJSONObject(i) ?: continue
            if (m.optString("categoryName") != "Bóng đá") continue
            val matchTimeSec = m.optLong("matchTime", 0L) / 1000L
            val isLive = matchTimeSec > 0 && nowSec in matchTimeSec..(matchTimeSec + 7200)
            val home = XoiLacParser.formatClubName(m.optString("hostName"))
            val away = XoiLacParser.formatClubName(m.optString("guestName"))
            val title = if (home.isNotEmpty() && away.isNotEmpty()) "$home vs $away" else m.optString("subCateName", "Bóng đá")
            val anchors = m.optJSONArray("anchors") ?: continue
            val anchorTargets = ArrayList<AltSourceTarget>()
            val blvNames = ArrayList<String>()
            var fallbackIcon = ""
            for (j in 0 until anchors.length()) {
                val a = anchors.optJSONObject(j) ?: continue
                val room = a.optJSONObject("anchor")?.optString("roomNum").orEmpty()
                val nick = a.optString("nickName").trim().ifEmpty { "BLV ${j + 1}" }
                if (room.isNotEmpty()) {
                    anchorTargets.add(AltSourceTarget(nick, room))
                    blvNames.add(nick)
                }
                if (fallbackIcon.isEmpty()) fallbackIcon = a.optString("icon")
            }
            if (anchorTargets.isEmpty()) continue
            val firstRoom = anchorTargets[0].target
            val distinctBlv = blvNames.distinct()
            val blvSummary = if (distinctBlv.size <= 3) distinctBlv.joinToString(", ")
            else "${distinctBlv.take(3).joinToString(", ")} (+${distinctBlv.size - 3})"

            out.add(
                FootballItem(
                    id = "socolive:$firstRoom",
                    provider = "SoCoLive",
                    type = "live",
                    title = title,
                    league = m.optString("subCateName", "Bóng đá"),
                    commentator = blvSummary,
                    homeTeam = home,
                    awayTeam = away,
                    homeLogo = m.optString("hostIcon"),
                    awayLogo = m.optString("guestIcon"),
                    poster = m.optString("hostIcon").ifEmpty { fallbackIcon },
                    startTimeEpochSec = matchTimeSec,
                    isLive = isLive,
                    target = firstRoom,
                    altTargets = anchorTargets
                )
            )
        }
        return out
    }

    suspend fun resolveSoCoLive(item: FootballItem, config: RemoteConfig): List<StreamOption> = coroutineScope {
        val rooms = if (item.altTargets.isNotEmpty()) {
            item.altTargets.take(6)
        } else {
            listOf(AltSourceTarget(item.commentator.ifEmpty { "SoCoLive" }, item.target))
        }
        val showBlvPrefix = rooms.size > 1
        val bases = (listOf(activeSoCoBase) + config.urlsFor("socolive")).distinct()

        val resolvedPerRoom = rooms.mapIndexed { idx, roomTarget ->
            async {
                try {
                    val candidates = bases.map { "$it/room/${roomTarget.target}/detail.json?v=${System.currentTimeMillis()}" }
                    val (_, text) = fetchFirstAvailable(candidates, callTimeoutSec = 5L)
                    val payload = parseJsonp(text)
                    val stream = payload.optJSONObject("data")?.optJSONObject("stream") ?: return@async emptyList()
                    val list = ArrayList<StreamOption>()
                    val prefix = if (showBlvPrefix) "${roomTarget.label} • " else ""
                    if (idx == 0) {
                        stream.optString("hdM3u8").takeIf { it.startsWith("http") }?.let {
                            list.add(StreamOption("${prefix}HLS HD", it, "hls"))
                        }
                        stream.optString("m3u8").takeIf { it.startsWith("http") }?.let {
                            list.add(StreamOption("${prefix}HLS", it, "hls"))
                        }
                        stream.optString("hdFlv").takeIf { it.startsWith("http") }?.let {
                            list.add(StreamOption("${prefix}FLV HD", it, "flv"))
                        }
                        stream.optString("flv").takeIf { it.startsWith("http") }?.let {
                            list.add(StreamOption("${prefix}FLV", it, "flv"))
                        }
                    } else {
                        val hls = stream.optString("hdM3u8").takeIf { it.startsWith("http") }
                            ?: stream.optString("m3u8").takeIf { it.startsWith("http") }
                        if (hls != null) {
                            list.add(StreamOption("${roomTarget.label} • HD", hls, "hls"))
                        }
                        val flv = stream.optString("hdFlv").takeIf { it.startsWith("http") }
                            ?: stream.optString("flv").takeIf { it.startsWith("http") }
                        if (flv != null && (hls == null || list.isEmpty())) {
                            list.add(StreamOption("${roomTarget.label} • FLV", flv, "flv"))
                        }
                    }
                    list
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }.awaitAll().flatten()

        resolvedPerRoom
    }

    // --- 2. Xôi Lạc ---
    suspend fun fetchXoiLac(config: RemoteConfig): List<FootballItem> = coroutineScope {
        val candidates = (config.urlsFor("xoilac") + listOf(xoiLacHome)).distinct()
        val (finalUrl, html) = fetchFirstAvailable(candidates)
        val origin = URL(finalUrl).let { "${it.protocol}://${it.host}" }
        xoiLacHome = origin

        val nowSec = System.currentTimeMillis() / 1000L
        val out = ArrayList<FootballItem>()
        val seen = HashSet<String>()

        fun appendFromHtml(chunkHtml: String) {
            val parsed = XoiLacParser.parseFootballCards(chunkHtml, origin, nowSec)
            android.util.Log.d("BongDaTV", "XoiLac chunk len=${chunkHtml.length} parsed=${parsed.size} firstLeague=${parsed.firstOrNull()?.league}")
            for (item in parsed) {
                if (seen.add(item.target)) {
                    out.add(item)
                }
            }
        }

        appendFromHtml(html)

        // Fetch paginated football matches (load-more pages 2..3) for today & tomorrow without slowing mobile devices
        val sportTime = XoiLacParser.extractFootballSportTime(html)
        val ajaxHeaders = mapOf(
            "Referer" to "$origin/",
            "X-Requested-With" to "XMLHttpRequest"
        )
        val extraHtmls = (2..3).map { page ->
            async {
                try {
                    val query = if (sportTime.isNotEmpty()) "?t=$sportTime" else ""
                    val url = "$origin/sport/football/load-more/home/page/$page/per/20$query"
                    val (_, body) = getText(url, ajaxHeaders, callTimeoutSec = 5L)
                    val json = JSONObject(body)
                    if (json.optBoolean("success", false)) {
                        json.optJSONObject("data")?.optString("html").orEmpty()
                    } else ""
                } catch (_: Exception) {
                    ""
                }
            }
        }.awaitAll()

        for (extraHtml in extraHtmls) {
            if (extraHtml.isNotEmpty()) {
                appendFromHtml(extraHtml)
            }
        }

        out
    }

    suspend fun resolveXoiLac(item: FootballItem): List<StreamOption> = coroutineScope {
        val targets = if (item.altTargets.size > 1) {
            item.altTargets.take(4)
        } else {
            listOf(AltSourceTarget(item.commentator.ifEmpty { "Server" }, item.target))
        }
        val showLabelPrefix = targets.size > 1

        val perTarget = targets.map { targetEntry ->
            async {
                resolveXoiLacSinglePage(
                    matchUrl = targetEntry.target,
                    prefix = if (showLabelPrefix) "${targetEntry.label} • " else ""
                )
            }
        }.awaitAll().flatten()

        perTarget.distinctBy { it.url }
    }

    private suspend fun resolveXoiLacSinglePage(matchUrl: String, prefix: String): List<StreamOption> = coroutineScope {
        val (finalUrl, html) = getText(matchUrl, mapOf("Referer" to xoiLacHome))
        val origin = URL(finalUrl).let { "${it.protocol}://${it.host}" }
        val headers = mapOf("User-Agent" to HttpClientProvider.USER_AGENT, "Referer" to "$origin/")
        val streams = ArrayList<StreamOption>()

        val listMatch = Regex("""var\s+list_stream\s*=\s*(\[[\s\S]*?\]);""").find(html)
        if (listMatch != null) {
            try {
                val arr = JSONArray(listMatch.groupValues[1])
                val ajaxUrls = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    val u = when (item) {
                        is JSONArray -> item.optString(0)
                        is String -> item
                        else -> ""
                    }
                    if (u.startsWith("http")) ajaxUrls.add(u)
                }
                val resolved = ajaxUrls.take(4).mapIndexed { idx, ajaxUrl ->
                    async {
                        try {
                            val (_, body) = getText(ajaxUrl, headers)
                            val streamMatch = Regex("""https?://[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*""", RegexOption.IGNORE_CASE).find(body)
                            val streamUrl = streamMatch?.value?.replace("\\/", "/")
                                ?: run {
                                    val j = JSONObject(body)
                                    listOf(
                                        j.optString("url"),
                                        j.optString("link"),
                                        j.optString("stream"),
                                        j.optJSONObject("data")?.optString("url").orEmpty(),
                                        j.optJSONObject("data")?.optString("link").orEmpty()
                                    ).firstOrNull { it.startsWith("http") }
                                }
                            if (streamUrl != null) {
                                StreamOption(
                                    label = "${prefix}Server ${idx + 1}",
                                    url = streamUrl,
                                    type = if (streamUrl.contains(".flv", true)) "flv" else "hls",
                                    headers = headers
                                )
                            } else null
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
                streams.addAll(resolved)
            } catch (_: Exception) {
            }
        }

        if (streams.isEmpty()) {
            val direct = Regex("""https?://[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*""", RegexOption.IGNORE_CASE)
                .findAll(html).map { it.value.replace("\\/", "/") }.distinct().take(4).toList()
            direct.forEachIndexed { i, u ->
                streams.add(StreamOption("${prefix}HLS ${i + 1}", u, if (u.contains(".flv", true)) "flv" else "hls", headers))
            }
        }
        streams
    }

    // --- 3. ON Plus Football Highlights ---
    suspend fun fetchOnPlusHighlights(config: RemoteConfig): List<FootballItem> {
        val (_, body) = fetchFirstAvailable(config.urlsFor("onplusApi"))
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val blockRegex = Regex("CHAMPIONS|EUROPA|CONFERENCE|LA LIGA|LIGUE 1|BÓNG ĐÁ|HIGHLIGHT|FOOTBALL|UEFA|PREMIER|SERIE A|BUNDESLIGA", RegexOption.IGNORE_CASE)
        val out = ArrayList<FootballItem>()
        val seen = HashSet<String>()

        for (i in 0 until data.length()) {
            val block = data.optJSONObject(i) ?: continue
            val blockName = block.optString("name")
            if (blockName.contains("KÊNH TV", ignoreCase = true)) continue
            if (!blockRegex.containsMatchIn(blockName)) continue

            val events = block.optJSONArray("events") ?: continue
            for (j in 0 until events.length()) {
                val ev = events.optJSONObject(j) ?: continue
                val evId = ev.optString("id")
                if (evId.isEmpty() || !seen.add(evId)) continue
                val type = ev.optInt("type", 2)
                val target = "id=${URLEncoder.encode(evId, "UTF-8")}&type=$type"
                val poster = ev.optString("thumbnail_horizontal").ifEmpty { ev.optString("thumbnail") }
                out.add(
                    FootballItem(
                        id = "onplus:$evId",
                        provider = "ON Plus",
                        type = "highlight",
                        title = ev.optString("name", "Highlight"),
                        league = blockName,
                        commentator = "",
                        homeTeam = "",
                        awayTeam = "",
                        homeLogo = "",
                        awayLogo = "",
                        poster = poster,
                        startTimeEpochSec = 0L,
                        isLive = block.optBoolean("is_live", false),
                        target = target
                    )
                )
            }
        }
        return out
    }

    suspend fun resolveOnPlus(query: String, config: RemoteConfig): List<StreamOption> {
        val webBase = config.urlsFor("onplusWeb").firstOrNull() ?: "https://onplus.com.vn"
        val buildId = onPlusBuildId ?: run {
            val (_, html) = getText(webBase)
            val m = Regex("""<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)</script>""").find(html)
                ?: throw IllegalStateException("OnPlus __NEXT_DATA__ missing")
            JSONObject(m.groupValues[1]).getString("buildId").also { onPlusBuildId = it }
        }
        val headers = mapOf("User-Agent" to HttpClientProvider.USER_AGENT, "Referer" to webBase)
        val (_, jsonText) = getText("$webBase/_next/data/$buildId/video.json?$query", headers)
        val urls = LinkedHashSet<String>()
        for (m in Regex("""https?://[^\s"'\\<>]+\.(?:m3u8|mpd|mp4|flv)[^\s"'\\<>]*""", RegexOption.IGNORE_CASE).findAll(jsonText)) {
            urls.add(m.value.replace("\\/", "/"))
        }
        return urls.take(4).mapIndexed { idx, u ->
            StreamOption(
                label = if (u.contains(".mpd", true)) "DASH #${idx + 1}" else "HLS #${idx + 1}",
                url = u,
                type = if (u.contains(".mpd", true)) "dash" else "hls",
                headers = headers
            )
        }
    }

    // --- 4. HighLight 24h ---
    suspend fun fetchHighlight24(config: RemoteConfig): List<FootballItem> {
        val (finalUrl, html) = fetchFirstAvailable(config.urlsFor("highlight24"))
        val origin = URL(finalUrl).let { "${it.protocol}://${it.host}" }
        val out = ArrayList<FootballItem>()
        val seen = HashSet<String>()
        val artRegex = Regex("""<article\b[\s\S]*?</article>""", RegexOption.IGNORE_CASE)
        val linkRegex = Regex("""href=["']([^"']*video-bong-da[^"']+)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val imgRegex = Regex("""<img\b[^>]*?(?:data-original|data-src|src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        for (artMatch in artRegex.findAll(html)) {
            val art = artMatch.value
            val linkM = linkRegex.find(art) ?: continue
            val rawHref = linkM.groupValues[1]
            val href = if (rawHref.startsWith("http")) rawHref else "$origin$rawHref"
            if (!seen.add(href)) continue

            var rawTitle = decodeEntities(linkM.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim())
            if (rawTitle.isEmpty()) {
                rawTitle = Regex("""title=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(art)?.groupValues?.get(1)?.let(::decodeEntities) ?: "Highlight Bóng đá"
            }
            rawTitle = rawTitle.replace(Regex("^Video bóng đá\\s*", RegexOption.IGNORE_CASE), "").trim()
            val paren = Regex("""^(.*?)\s*\(([^)]+)\)$""").find(rawTitle)
            val title = paren?.groupValues?.get(1)?.trim() ?: rawTitle
            val league = paren?.groupValues?.get(2)?.trim() ?: "Highlight 24h"
            val poster = imgRegex.find(art)?.groupValues?.get(1).orEmpty()
            val encoded = Base64.encodeToString(href.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

            out.add(
                FootballItem(
                    id = "hl24:$encoded",
                    provider = "HighLight 24h",
                    type = "highlight",
                    title = title,
                    league = league,
                    commentator = "",
                    homeTeam = "",
                    awayTeam = "",
                    homeLogo = "",
                    awayLogo = "",
                    poster = poster,
                    startTimeEpochSec = 0L,
                    isLive = false,
                    target = href
                )
            )
            if (out.size >= 25) break
        }
        return out
    }

    suspend fun resolveHighlight24(articleUrl: String): List<StreamOption> {
        val origin = URL(articleUrl).let { "${it.protocol}://${it.host}" }
        val headers = mapOf("User-Agent" to HttpClientProvider.USER_AGENT, "Referer" to origin)
        val (_, html) = getText(articleUrl, headers)
        val urls = LinkedHashSet<String>()
        Regex("""var\s+urlStream\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.let { urls.add(it) }
        Regex("""https?://[^\s"'\\<>]+\.(?:m3u8|mp4)[^\s"'\\<>]*""", RegexOption.IGNORE_CASE).findAll(html).forEach {
            urls.add(it.value.replace("\\/", "/"))
        }
        return urls.take(4).mapIndexed { idx, u ->
            StreamOption(
                label = if (u.contains(".mp4", true)) "MP4 #${idx + 1}" else "HLS #${idx + 1}",
                url = u,
                type = if (u.contains(".mp4", true)) "mp4" else "hls",
                headers = headers
            )
        }
    }

    // --- 5. Extra Feeds from GitHub sources.json (M3U / JSON) ---
    suspend fun fetchExtraFeed(feed: ExtraFeedConfig): List<FootballItem> {
        val (_, body) = getText(feed.url)
        return if (feed.type == "json" || body.trimStart().startsWith("{") || body.trimStart().startsWith("[")) {
            ExtraFeedParser.parseJsonFeed(feed.name, body)
        } else {
            ExtraFeedParser.parseM3u(feed.name, body)
        }
    }

    private fun parseJsonp(text: String): JSONObject {
        val start = text.indexOf('(')
        val end = text.lastIndexOf(')')
        val clean = if (start != -1 && end > start) text.substring(start + 1, end) else text
        return JSONObject(clean)
    }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
