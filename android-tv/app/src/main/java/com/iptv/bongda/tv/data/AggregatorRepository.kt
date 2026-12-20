package com.iptv.bongda.tv.data

import android.content.Context
import com.iptv.bongda.tv.model.AltSourceTarget
import com.iptv.bongda.tv.model.FeedResult
import com.iptv.bongda.tv.model.FetchMode
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.ProviderSourceRef
import com.iptv.bongda.tv.model.RemoteConfig
import com.iptv.bongda.tv.model.SportType
import com.iptv.bongda.tv.model.StreamOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

class AggregatorRepository(context: Context) {
    private val appContext = context.applicationContext
    private val client = HttpClientProvider.get(appContext)
    private val settings = SettingsStore(appContext)
    private val direct = DirectProviders(client)
    private val cacheFile = File(appContext.cacheDir, "feed_cache_v1.json")

    @Volatile
    private var lastConfig: RemoteConfig = RemoteConfig()

    companion object {
        val MATCH_TIME_ASC_COMPARATOR: Comparator<FootballItem> = compareBy(
            { if (it.startTimeEpochSec > 0L) it.startTimeEpochSec else Long.MAX_VALUE },
            { it.title.lowercase() },
            { it.provider.lowercase() },
            { it.commentator.lowercase() }
        )
    }

    suspend fun loadFeed(): FeedResult = loadFeedProgressive {}

    suspend fun loadFeedProgressive(onPartial: suspend (FeedResult) -> Unit): FeedResult {
        val mode = settings.fetchMode
        val backendUrl = settings.backendUrl

        if (mode == FetchMode.BACKEND && backendUrl.isNotEmpty()) {
            return loadFromBackend(backendUrl)
        }
        if (mode == FetchMode.AUTO && backendUrl.isNotEmpty()) {
            try {
                return loadFromBackend(backendUrl)
            } catch (_: Exception) {
                // Fall back to direct providers + GitHub sources.json
            }
        }
        return loadDirectProgressive(onPartial)
    }

    suspend fun resolveStreams(item: FootballItem): List<StreamOption> {
        val source = item.effectiveSources.first()
        return resolveStreamsForSource(source, item)
    }

    suspend fun resolveStreamsForSource(
        source: ProviderSourceRef,
        parentItem: FootballItem
    ): List<StreamOption> {
        if (source.directStreams.isNotEmpty()) {
            return source.directStreams
        }

        val proxyItem = parentItem.copy(
            id = source.id,
            provider = source.provider,
            target = source.target,
            commentator = source.commentator.ifEmpty { parentItem.commentator },
            directStreams = source.directStreams,
            altTargets = source.altTargets
        )

        val mode = settings.fetchMode
        val backendUrl = settings.backendUrl
        if (mode != FetchMode.DIRECT && backendUrl.isNotEmpty()) {
            try {
                val streams = resolveFromBackend(backendUrl, proxyItem)
                if (streams.isNotEmpty()) return streams
            } catch (_: Exception) {
                if (mode == FetchMode.BACKEND) throw IllegalStateException("Backend lỗi hoặc không kết nối được")
            }
        }

        val cfg = lastConfig
        val prefix = proxyItem.id.substringBefore(":")
        return when (prefix) {
            "socolive" -> direct.resolveSoCoLive(proxyItem, cfg)
            "xoilac" -> direct.resolveXoiLac(proxyItem)
            "vsc" -> direct.resolveVsc(proxyItem)
            "colatv" -> direct.resolveCoLaTv(proxyItem)
            "kp" -> direct.resolveMultiFeed(proxyItem, cfg)
            "onplus" -> direct.resolveOnPlus(proxyItem.target, cfg)
            "hl24" -> direct.resolveHighlight24(proxyItem.target)
            else -> emptyList()
        }
    }

    private suspend fun loadFromBackend(baseUrl: String): FeedResult = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl/api/feed.json").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Backend HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val matches = parseItems(json.optJSONArray("matches"))
            val highlights = parseItems(json.optJSONArray("highlights"))
            FeedResult(matches, highlights, "Backend ($baseUrl)")
        }
    }

    private suspend fun resolveFromBackend(baseUrl: String, item: FootballItem): List<StreamOption> =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/api/resolve?id=${URLEncoder.encode(item.id, "UTF-8")}&target=${URLEncoder.encode(item.target, "UTF-8")}"
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Backend resolve HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                val arr = json.optJSONArray("streams") ?: return@withContext emptyList()
                val out = ArrayList<StreamOption>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val streamUrl = o.optString("url")
                    if (!streamUrl.startsWith("http")) continue
                    val hdrObj = o.optJSONObject("headers")
                    val headers = HashMap<String, String>()
                    hdrObj?.keys()?.forEach { k -> headers[k] = hdrObj.optString(k) }
                    out.add(
                        StreamOption(
                            label = o.optString("label", "Server ${i + 1}"),
                            url = streamUrl,
                            type = o.optString("type", "hls"),
                            headers = headers
                        )
                    )
                }
                out
            }
        }

    private suspend fun loadDirectProgressive(onPartial: suspend (FeedResult) -> Unit): FeedResult = coroutineScope {
        val cached = withContext(Dispatchers.IO) { readFeedCache() }
        if (cached != null && (cached.matches.isNotEmpty() || cached.highlights.isNotEmpty())) {
            onPartial(cached.copy(sourceLabel = "Cache • Đang cập nhật…"))
        }

        val outcome = RemoteConfigManager.loadConfig(client, settings)
        val cfg = outcome.config
        lastConfig = cfg
        val disabled = cfg.disabledProviders

        val mutex = Mutex()
        val liveMatches = ArrayList<FootballItem>()
        val liveHighlights = ArrayList<FootballItem>()
        var hasFreshMatches = false
        var hasFreshHighlights = false

        suspend fun publishUpdate(newMatches: List<FootballItem> = emptyList(), newHighlights: List<FootballItem> = emptyList()) {
            if (newMatches.isEmpty() && newHighlights.isEmpty()) return
            val snapshot = mutex.withLock {
                if (newMatches.isNotEmpty()) {
                    liveMatches.addAll(newMatches)
                    hasFreshMatches = true
                }
                if (newHighlights.isNotEmpty()) {
                    liveHighlights.addAll(newHighlights)
                    hasFreshHighlights = true
                }
                val currentMatches = if (hasFreshMatches) {
                    MatchMerger.merge(liveMatches).sortedWith(
                        compareByDescending<FootballItem> { it.isLive }
                            .thenByDescending { it.sourceCount }
                            .then(MATCH_TIME_ASC_COMPARATOR)
                    )
                } else {
                    cached?.matches.orEmpty()
                }
                val currentHighlights = if (hasFreshHighlights) {
                    liveHighlights.toList()
                } else {
                    cached?.highlights.orEmpty()
                }
                FeedResult(
                    matches = currentMatches,
                    highlights = currentHighlights,
                    sourceLabel = "${outcome.statusText} • Đang đồng bộ…"
                )
            }
            onPartial(snapshot)
        }

        val socoJob = async {
            val items = if ("socolive" in disabled) emptyList()
            else runCatching { direct.fetchSoCoLive(cfg) }.getOrDefault(emptyList())
            publishUpdate(newMatches = items)
            items
        }
        val xoiJob = async {
            val items = if ("xôi lạc" in disabled || "xoilac" in disabled) emptyList()
            else runCatching { direct.fetchXoiLac(cfg) }.getOrDefault(emptyList())
            publishUpdate(newMatches = items)
            items
        }
        val vscJob = async {
            val items = if ("vsc" in disabled) emptyList()
            else runCatching { direct.fetchVsc(cfg) }.getOrDefault(emptyList())
            publishUpdate(newMatches = items)
            items
        }
        val colaJob = async {
            val items = if ("colatv" in disabled || "cola tv" in disabled) emptyList()
            else runCatching { direct.fetchCoLaTv(cfg) }.getOrDefault(emptyList())
            publishUpdate(newMatches = items)
            items
        }
        val multiFeedJob = async {
            val items = if ("multifeed" in disabled) emptyList()
            else runCatching { direct.fetchMultiFeed(cfg) }.getOrDefault(emptyList())
            publishUpdate(newMatches = items)
            items
        }
        val onpJob = async {
            val items = if ("on plus" in disabled || "onplus" in disabled) emptyList()
            else runCatching { direct.fetchOnPlusHighlights(cfg) }.getOrDefault(emptyList())
            publishUpdate(newHighlights = items)
            items
        }
        val hlJob = async {
            val items = if ("highlight 24h" in disabled || "highlight24" in disabled) emptyList()
            else runCatching { direct.fetchHighlight24(cfg) }.getOrDefault(emptyList())
            publishUpdate(newHighlights = items)
            items
        }
        val extraJobs = cfg.extraFeeds.map { feed ->
            async {
                val items = runCatching { direct.fetchExtraFeed(feed) }.getOrDefault(emptyList())
                if (items.isNotEmpty()) {
                    publishUpdate(
                        newMatches = items.filter { it.type != "highlight" },
                        newHighlights = items.filter { it.type == "highlight" }
                    )
                }
                items
            }
        }

        val extraItems = extraJobs.awaitAll().flatten()
        val rawMatches = socoJob.await() + xoiJob.await() + vscJob.await() + colaJob.await() +
            multiFeedJob.await() + extraItems.filter { it.type != "highlight" }
        val finalMatches = MatchMerger.merge(rawMatches).sortedWith(
            compareByDescending<FootballItem> { it.isLive }
                .thenByDescending { it.sourceCount }
                .then(MATCH_TIME_ASC_COMPARATOR)
        )
        val finalHighlights = onpJob.await() + hlJob.await() + extraItems.filter { it.type == "highlight" }

        val finalResult = if (!hasFreshMatches && !hasFreshHighlights && cached != null) {
            cached.copy(sourceLabel = "Cache (offline)")
        } else {
            val res = FeedResult(finalMatches, finalHighlights, "${outcome.statusText} • DoH thông minh")
            withContext(Dispatchers.IO) { writeFeedCache(res) }
            res
        }
        finalResult
    }

    private fun readFeedCache(): FeedResult? {
        return try {
            if (!cacheFile.exists()) return null
            val json = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val matches = parseItems(json.optJSONArray("matches"))
            val highlights = parseItems(json.optJSONArray("highlights"))
            if (matches.isEmpty() && highlights.isEmpty()) null
            else FeedResult(matches, highlights, json.optString("sourceLabel", "Cache"))
        } catch (_: Exception) {
            null
        }
    }

    private fun writeFeedCache(feed: FeedResult) {
        try {
            if (feed.matches.isEmpty() && feed.highlights.isEmpty()) return
            val root = JSONObject().apply {
                put("sourceLabel", feed.sourceLabel)
                put("matches", serializeItems(feed.matches))
                put("highlights", serializeItems(feed.highlights))
            }
            cacheFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    private fun serializeItems(list: List<FootballItem>): JSONArray {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("provider", item.provider)
                put("type", item.type)
                put("title", item.title)
                put("league", item.league)
                put("commentator", item.commentator)
                put("homeTeam", item.homeTeam)
                put("awayTeam", item.awayTeam)
                put("homeLogo", item.homeLogo)
                put("awayLogo", item.awayLogo)
                put("poster", item.poster)
                put("startTimeEpochSec", item.startTimeEpochSec)
                put("isLive", item.isLive)
                put("target", item.target)
                put("statusLabel", item.statusLabel)
                put("scoreText", item.scoreText)
                put("sport", item.sport)
                if (item.altTargets.isNotEmpty()) {
                    val altArr = JSONArray()
                    for (a in item.altTargets) {
                        altArr.put(JSONObject().apply {
                            put("label", a.label)
                            put("target", a.target)
                        })
                    }
                    put("altTargets", altArr)
                }
                if (item.mergedSources.isNotEmpty()) {
                    val srcArr = JSONArray()
                    for (src in item.mergedSources) {
                        srcArr.put(JSONObject().apply {
                            put("id", src.id)
                            put("provider", src.provider)
                            put("target", src.target)
                            put("commentator", src.commentator)
                            if (src.altTargets.isNotEmpty()) {
                                val altArr = JSONArray()
                                for (a in src.altTargets) {
                                    altArr.put(JSONObject().apply {
                                        put("label", a.label)
                                        put("target", a.target)
                                    })
                                }
                                put("altTargets", altArr)
                            }
                        })
                    }
                    put("mergedSources", srcArr)
                }
            })
        }
        return arr
    }

    private fun parseItems(arr: JSONArray?): List<FootballItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<FootballItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val altList = ArrayList<AltSourceTarget>()
            val altArr = o.optJSONArray("altTargets")
            if (altArr != null) {
                for (j in 0 until altArr.length()) {
                    val ao = altArr.optJSONObject(j) ?: continue
                    val t = ao.optString("target")
                    if (t.isNotEmpty()) {
                        altList.add(AltSourceTarget(ao.optString("label"), t))
                    }
                }
            }
            val mergedSrcList = ArrayList<ProviderSourceRef>()
            val srcArr = o.optJSONArray("mergedSources")
            if (srcArr != null) {
                for (j in 0 until srcArr.length()) {
                    val so = srcArr.optJSONObject(j) ?: continue
                    val sid = so.optString("id")
                    val starget = so.optString("target")
                    if (sid.isEmpty() && starget.isEmpty()) continue
                    val sAlt = ArrayList<AltSourceTarget>()
                    val sAltArr = so.optJSONArray("altTargets")
                    if (sAltArr != null) {
                        for (k in 0 until sAltArr.length()) {
                            val ao = sAltArr.optJSONObject(k) ?: continue
                            val t = ao.optString("target")
                            if (t.isNotEmpty()) sAlt.add(AltSourceTarget(ao.optString("label"), t))
                        }
                    }
                    mergedSrcList.add(
                        ProviderSourceRef(
                            id = sid,
                            provider = so.optString("provider"),
                            target = starget,
                            commentator = so.optString("commentator"),
                            altTargets = sAlt
                        )
                    )
                }
            }
            out.add(
                FootballItem(
                    id = o.optString("id"),
                    provider = o.optString("provider"),
                    type = o.optString("type", "live"),
                    title = o.optString("title"),
                    league = o.optString("league"),
                    commentator = o.optString("commentator"),
                    homeTeam = o.optString("homeTeam"),
                    awayTeam = o.optString("awayTeam"),
                    homeLogo = o.optString("homeLogo"),
                    awayLogo = o.optString("awayLogo"),
                    poster = o.optString("poster"),
                    startTimeEpochSec = o.optLong("startTimeEpochSec", 0L),
                    isLive = o.optBoolean("isLive", false),
                    target = o.optString("target"),
                    statusLabel = o.optString("statusLabel"),
                    scoreText = o.optString("scoreText"),
                    altTargets = altList,
                    sport = o.optString("sport", SportType.FOOTBALL.id),
                    mergedSources = mergedSrcList
                )
            )
        }
        return out
    }
}
