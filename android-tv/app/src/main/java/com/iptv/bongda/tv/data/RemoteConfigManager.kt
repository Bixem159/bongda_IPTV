package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.ExtraFeedConfig
import com.iptv.bongda.tv.model.RemoteConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ConfigLoadOutcome(
    val config: RemoteConfig,
    val statusText: String
)

object RemoteConfigManager {

    fun parseConfig(jsonText: String): RemoteConfig {
        val root = JSONObject(jsonText)
        val version = root.optInt("version", 1)

        val disabled = LinkedHashSet<String>()
        val disabledArr = root.optJSONArray("disabledProviders")
        if (disabledArr != null) {
            for (i in 0 until disabledArr.length()) {
                val v = disabledArr.optString(i).trim()
                if (v.isNotEmpty()) disabled.add(v.lowercase())
            }
        }

        val domains = LinkedHashMap<String, List<String>>(RemoteConfig.DEFAULT_DOMAINS)
        val domainsObj = root.optJSONObject("domains")
        if (domainsObj != null) {
            val keys = domainsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = domainsObj.optJSONArray(k)
                val urls = ArrayList<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i).trim().trimEnd('/')
                        if (u.startsWith("http")) {
                            // Preserve trailing slash for onplusApi if needed
                            val finalU = if (k == "onplusApi" && !u.endsWith("/")) "$u/" else u
                            urls.add(finalU)
                        }
                    }
                } else {
                    val single = domainsObj.optString(k).trim()
                    if (single.startsWith("http")) urls.add(single)
                }
                if (urls.isNotEmpty()) domains[k] = urls
            }
        }

        val extraFeeds = ArrayList<ExtraFeedConfig>()
        val feedsArr = root.optJSONArray("extraFeeds")
        if (feedsArr != null) {
            for (i in 0 until feedsArr.length()) {
                val o = feedsArr.optJSONObject(i) ?: continue
                val enabled = o.optBoolean("enabled", true)
                val url = o.optString("url").trim()
                if (!enabled || !url.startsWith("http")) continue
                extraFeeds.add(
                    ExtraFeedConfig(
                        name = o.optString("name").trim().ifEmpty { "Nguồn #${i + 1}" },
                        type = o.optString("type", "m3u").trim().lowercase(),
                        url = url,
                        enabled = true
                    )
                )
            }
        }

        return RemoteConfig(
            version = version,
            disabledProviders = disabled,
            domains = domains,
            extraFeeds = extraFeeds
        )
    }

    suspend fun loadConfig(client: OkHttpClient, settings: SettingsStore): ConfigLoadOutcome {
        val url = settings.configUrl
        if (url.isEmpty()) {
            return ConfigLoadOutcome(RemoteConfig(), "Mặc định trong app")
        }

        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                val shortClient = client.newBuilder()
                    .callTimeout(3, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", HttpClientProvider.USER_AGENT)
                    .build()
                shortClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }
        }

        fetched.getOrNull()?.let { raw ->
            val parsed = runCatching { parseConfig(raw) }.getOrNull()
            if (parsed != null) {
                settings.cachedConfigJson = raw
                return ConfigLoadOutcome(parsed, "GitHub v${parsed.version}")
            }
        }

        loadCachedConfig(settings)?.let { return it }

        return ConfigLoadOutcome(RemoteConfig(), "Mặc định (GitHub lỗi)")
    }

    fun loadCachedConfig(settings: SettingsStore): ConfigLoadOutcome? {
        val cachedRaw = settings.cachedConfigJson
        if (cachedRaw.isNotEmpty()) {
            val parsed = runCatching { parseConfig(cachedRaw) }.getOrNull()
            if (parsed != null) {
                return ConfigLoadOutcome(parsed, "Cache GitHub")
            }
        }
        return null
    }
}
