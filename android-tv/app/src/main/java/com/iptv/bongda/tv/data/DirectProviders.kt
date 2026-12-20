package com.iptv.bongda.tv.data

import android.util.Base64
import com.iptv.bongda.tv.model.AltSourceTarget
import com.iptv.bongda.tv.model.ExtraFeedConfig
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.RemoteConfig
import com.iptv.bongda.tv.model.SportType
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
    private var vscHome = "https://vsc9.vip"

    @Volatile
    private var coLaTvBase = "https://api.colatv88xd.cc"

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
            val category = m.optString("categoryName").trim()
            val sport = MatchMerger.detectSportFromText(category)
            if (sport == SportType.OTHER.id) continue
            val sportLabel = SportType.fromId(sport).label
            val matchTimeSec = m.optLong("matchTime", 0L) / 1000L
            val isLive = matchTimeSec > 0 && nowSec in matchTimeSec..(matchTimeSec + 7200)
            val home = XoiLacParser.formatClubName(m.optString("hostName"))
            val away = XoiLacParser.formatClubName(m.optString("guestName"))
            val title = if (home.isNotEmpty() && away.isNotEmpty()) "$home vs $away" else m.optString("subCateName", sportLabel)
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
                    league = m.optString("subCateName", sportLabel),
                    commentator = blvSummary,
                    homeTeam = home,
                    awayTeam = away,
                    homeLogo = m.optString("hostIcon"),
                    awayLogo = m.optString("guestIcon"),
                    poster = m.optString("hostIcon").ifEmpty { fallbackIcon },
                    startTimeEpochSec = matchTimeSec,
                    isLive = isLive,
                    target = firstRoom,
                    altTargets = anchorTargets,
                    sport = sport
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
            val parsed = XoiLacParser.parseAllCards(chunkHtml, origin, nowSec)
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
        val ajaxHeaders = mapOf("User-Agent" to HttpClientProvider.USER_AGENT, "Referer" to "$origin/")
        // Match pages are only used to discover streams; the stream CDN rejects the
        // match-page origin as Referer (HTTP 403), so fallback streams send no Referer.
        val fallbackHeaders = mapOf("User-Agent" to HttpClientProvider.USER_AGENT)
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
                            // Player iframe lives on the ajax host (e.g. xlz.domainkqt.cc); its CDN
                            // only accepts that origin as Referer.
                            val streamHeaders = mapOf(
                                "User-Agent" to HttpClientProvider.USER_AGENT,
                                "Referer" to URL(ajaxUrl).let { "${it.protocol}://${it.host}/" }
                            )
                            val (_, body) = getText(ajaxUrl, ajaxHeaders)
                            val urlStreamVar = Regex("""var\s+urlStream\s*=\s*["']([^"']+)["']""")
                                .find(body)?.groupValues?.get(1)?.replace("\\/", "/").orEmpty()
                            val streamMatch = Regex("""https?://[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*""", RegexOption.IGNORE_CASE).find(body)
                            val streamUrl = urlStreamVar.takeIf { it.startsWith("http") }
                                ?: streamMatch?.value?.replace("\\/", "/")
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
                                    headers = streamHeaders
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
                streams.add(StreamOption("${prefix}Server ${i + 1}", u, if (u.contains(".flv", true)) "flv" else "hls", fallbackHeaders))
            }
        }
        streams
    }

    // --- 3. VSC ---
    suspend fun fetchVsc(config: RemoteConfig): List<FootballItem> {
        val candidates = (config.urlsFor("vsc") + listOf(vscHome)).distinct()
        val (finalUrl, html) = fetchFirstAvailable(candidates, callTimeoutSec = 12L)
        vscHome = URL(finalUrl).let { "${it.protocol}://${it.host}" }
        return VscParser.parseMatches(html)
    }

    suspend fun resolveVsc(item: FootballItem): List<StreamOption> {
        if (item.directStreams.isNotEmpty()) return item.directStreams
        val (_, html) = fetchFirstAvailable(listOf(vscHome), callTimeoutSec = 12L)
        val match = VscParser.parseMatches(html).firstOrNull { it.id == item.id }
        return match?.directStreams.orEmpty()
    }

    // --- 4. CoLaTv ---
    suspend fun fetchCoLaTv(config: RemoteConfig): List<FootballItem> {
        val bases = (config.urlsFor("colatv") + listOf(coLaTvBase)).distinct()
        val candidates = bases.map { "${it.trimEnd('/')}/api/matches?t=${System.currentTimeMillis()}" }
        val (finalUrl, body) = fetchFirstAvailable(candidates, callTimeoutSec = 12L)
        coLaTvBase = URL(finalUrl).let { "${it.protocol}://${it.host}" }
        return CoLaTvParser.parseMatches(body, footballOnly = false)
    }

    suspend fun resolveCoLaTv(item: FootballItem): List<StreamOption> {
        if (item.directStreams.isNotEmpty()) return item.directStreams
        val url = "${coLaTvBase.trimEnd('/')}/api/matches?t=${System.currentTimeMillis()}"
        val (_, body) = fetchFirstAvailable(listOf(url), callTimeoutSec = 12L)
        val match = CoLaTvParser.parseMatches(body, footballOnly = false).firstOrNull { it.id == item.id }
        return match?.directStreams.orEmpty()
    }

    // --- 5. ON Plus Football Highlights ---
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
        val candidates = (config.urlsFor("highlight24") + listOf(
            "https://www.24h.com.vn/video-highlight-c953.html",
            "https://www.24h.com.vn/video-bong-da-hot-c508.html"
        )).distinct()
        var lastError: Exception? = null
        for (url in candidates) {
            try {
                val (finalUrl, html) = getText(url, callTimeoutSec = 15L)
                val items = Highlight24Parser.parseHighlights(html)
                android.util.Log.d(
                    "BongDaTV",
                    "24h url=$url final=$finalUrl len=${html.length} items=${items.size}"
                )
                if (items.isNotEmpty()) return items
            } catch (e: Exception) {
                android.util.Log.d("BongDaTV", "24h url=$url ERR ${e.javaClass.simpleName}: ${e.message}")
                lastError = e
            }
        }
        if (lastError != null) throw lastError
        return emptyList()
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

    // --- 5. Multi-Provider Sports Feed (S8 TV, Giờ Vàng, Sút Bóng, Xôi Gấc, Ném Biên, Chuối Chiên, Phá Làng, Gà Vàng, AntLive...) ---
    @Volatile
    private var multiFeedCacheItems: List<FootballItem> = emptyList()

    @Volatile
    private var multiFeedCacheAtMs: Long = 0L

    suspend fun fetchMultiFeed(config: RemoteConfig, forceRefresh: Boolean = true): List<FootballItem> {
        val nowMs = System.currentTimeMillis()
        if (!forceRefresh && multiFeedCacheItems.isNotEmpty() && nowMs - multiFeedCacheAtMs < 60_000L) {
            return multiFeedCacheItems
        }
        val candidates = config.urlsFor("multiFeed").distinct()
        if (candidates.isEmpty()) return emptyList()
        val (_, body) = fetchFirstAvailable(candidates, callTimeoutSec = 15L)
        val items = MultiFeedParser.parse(body, disabledProviders = config.disabledProviders)
        multiFeedCacheItems = items
        multiFeedCacheAtMs = nowMs
        android.util.Log.d(
            "BongDaTV",
            "MultiFeed parsed=${items.size} live=${items.count { it.isLive }} providers=${items.map { it.provider }.distinct().size}"
        )
        return items
    }

    suspend fun resolveMultiFeed(item: FootballItem, config: RemoteConfig): List<StreamOption> {
        if (item.directStreams.isNotEmpty()) return item.directStreams
        val items = fetchMultiFeed(config, forceRefresh = false)
        return items.firstOrNull { it.id == item.id }?.directStreams.orEmpty()
    }

    // --- 6. Extra Feeds from GitHub sources.json (M3U / JSON) ---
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
