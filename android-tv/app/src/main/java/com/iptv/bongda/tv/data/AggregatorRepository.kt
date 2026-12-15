package com.iptv.bongda.tv.data

import android.content.Context
import com.iptv.bongda.tv.model.FeedResult
import com.iptv.bongda.tv.model.FetchMode
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.RemoteConfig
import com.iptv.bongda.tv.model.StreamOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class AggregatorRepository(context: Context) {
    private val client = HttpClientProvider.get(context)
    private val settings = SettingsStore(context)
    private val direct = DirectProviders(client)

    @Volatile
    private var lastConfig: RemoteConfig = RemoteConfig()

    suspend fun loadFeed(): FeedResult {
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
        return loadDirect()
    }

    suspend fun resolveStreams(item: FootballItem): List<StreamOption> {
        if (item.directStreams.isNotEmpty()) {
            return item.directStreams
        }

        val mode = settings.fetchMode
        val backendUrl = settings.backendUrl
        if (mode != FetchMode.DIRECT && backendUrl.isNotEmpty()) {
            try {
                val streams = resolveFromBackend(backendUrl, item)
                if (streams.isNotEmpty()) return streams
            } catch (_: Exception) {
                if (mode == FetchMode.BACKEND) throw IllegalStateException("Backend lỗi hoặc không kết nối được")
            }
        }

        val cfg = lastConfig
        val prefix = item.id.substringBefore(":")
        return when (prefix) {
            "socolive" -> direct.resolveSoCoLive(item.target, cfg)
            "xoilac" -> direct.resolveXoiLac(item.target)
            "onplus" -> direct.resolveOnPlus(item.target, cfg)
            "hl24" -> direct.resolveHighlight24(item.target)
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

    private suspend fun loadDirect(): FeedResult = coroutineScope {
        val outcome = RemoteConfigManager.loadConfig(client, settings)
        val cfg = outcome.config
        lastConfig = cfg
        val disabled = cfg.disabledProviders

        val socoDef = async {
            if ("socolive" in disabled) emptyList()
            else runCatching { direct.fetchSoCoLive(cfg) }.getOrDefault(emptyList())
        }
        val xoiDef = async {
            if ("xôi lạc" in disabled || "xoilac" in disabled) emptyList()
            else runCatching { direct.fetchXoiLac(cfg) }.getOrDefault(emptyList())
        }
        val onpDef = async {
            if ("on plus" in disabled || "onplus" in disabled) emptyList()
            else runCatching { direct.fetchOnPlusHighlights(cfg) }.getOrDefault(emptyList())
        }
        val hlDef = async {
            if ("highlight 24h" in disabled || "highlight24" in disabled) emptyList()
            else runCatching { direct.fetchHighlight24(cfg) }.getOrDefault(emptyList())
        }
        val extraDefs = cfg.extraFeeds.map { feed ->
            async { runCatching { direct.fetchExtraFeed(feed) }.getOrDefault(emptyList()) }
        }

        val extraItems = extraDefs.awaitAll().flatten()
        val extraMatches = extraItems.filter { it.type != "highlight" }
        val extraHighlights = extraItems.filter { it.type == "highlight" }

        val matches = (socoDef.await() + xoiDef.await() + extraMatches).sortedWith(
            compareByDescending<FootballItem> { it.isLive }
                .thenBy { if (it.startTimeEpochSec > 0) it.startTimeEpochSec else Long.MAX_VALUE }
        )
        val highlights = onpDef.await() + hlDef.await() + extraHighlights
        FeedResult(matches, highlights, "${outcome.statusText} • DoH 1.1.1.1")
    }

    private fun parseItems(arr: JSONArray?): List<FootballItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<FootballItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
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
                    target = o.optString("target")
                )
            )
        }
        return out
    }
}
