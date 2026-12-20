package com.iptv.bongda.tv.model

import java.io.Serializable

enum class FetchMode(val id: String) {
    DIRECT("direct"),
    AUTO("auto"),
    BACKEND("backend");

    companion object {
        fun fromId(id: String?): FetchMode =
            entries.firstOrNull { it.id == id } ?: DIRECT
    }
}

enum class MainTab {
    FOOTBALL, OTHER_SPORTS, HIGHLIGHT
}

enum class FootballSubFilter {
    ALL, LIVE, TODAY, UPCOMING
}

enum class SportType(val id: String, val label: String) {
    FOOTBALL("football", "Bóng đá"),
    BASKETBALL("basketball", "Bóng rổ"),
    VOLLEYBALL("volleyball", "Bóng chuyền"),
    TENNIS("tennis", "Tennis"),
    ESPORTS("esports", "E-sports"),
    OTHER("other", "Khác");

    companion object {
        fun fromId(id: String?): SportType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: FOOTBALL
    }
}

data class StreamOption(
    val label: String,
    val url: String,
    val type: String, // "hls", "flv", "dash", "mp4"
    val headers: Map<String, String> = emptyMap()
) : Serializable

data class AltSourceTarget(
    val label: String,
    val target: String
) : Serializable

data class ProviderSourceRef(
    val id: String,
    val provider: String,
    val target: String,
    val commentator: String = "",
    val directStreams: List<StreamOption> = emptyList(),
    val altTargets: List<AltSourceTarget> = emptyList()
) : Serializable

data class FootballItem(
    val id: String,
    val provider: String,
    val type: String, // "live" or "highlight"
    val title: String,
    val league: String,
    val commentator: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeLogo: String,
    val awayLogo: String,
    val poster: String,
    val startTimeEpochSec: Long,
    val isLive: Boolean,
    val target: String,
    val directStreams: List<StreamOption> = emptyList(),
    val statusLabel: String = "",
    val scoreText: String = "",
    val altTargets: List<AltSourceTarget> = emptyList(),
    val sport: String = SportType.FOOTBALL.id,
    val mergedSources: List<ProviderSourceRef> = emptyList()
) : Serializable {

    val sportType: SportType
        get() = SportType.fromId(sport)

    val effectiveSources: List<ProviderSourceRef>
        get() = if (mergedSources.isNotEmpty()) {
            mergedSources
        } else {
            listOf(
                ProviderSourceRef(
                    id = id,
                    provider = provider,
                    target = target,
                    commentator = commentator,
                    directStreams = directStreams,
                    altTargets = altTargets
                )
            )
        }

    val sourceCount: Int
        get() = effectiveSources.size

    val distinctProviderNames: List<String>
        get() = effectiveSources.map { it.provider }.filter { it.isNotBlank() }.distinct()

    val providerSummary: String
        get() = distinctProviderNames.joinToString(" • ").ifEmpty { provider }
}

data class ExtraFeedConfig(
    val name: String,
    val type: String, // "m3u" or "json"
    val url: String,
    val enabled: Boolean = true
)

data class RemoteConfig(
    val version: Int = 1,
    val disabledProviders: Set<String> = emptySet(),
    val domains: Map<String, List<String>> = DEFAULT_DOMAINS,
    val extraFeeds: List<ExtraFeedConfig> = emptyList()
) {
    fun urlsFor(key: String): List<String> =
        domains[key]?.filter { it.startsWith("http") }?.ifEmpty { null }
            ?: DEFAULT_DOMAINS[key].orEmpty()

    companion object {
        val DEFAULT_DOMAINS: Map<String, List<String>> = mapOf(
            "socolive" to listOf("https://json.vnres.co"),
            "xoilac" to listOf("https://xoilacz.vip", "https://xoilacvav.tv"),
            "onplusApi" to listOf("https://tv-web.api.vinasports.com.vn/api/v2/publish/events/"),
            "onplusWeb" to listOf("https://onplus.com.vn"),
            "highlight24" to listOf("https://www.24h.com.vn/video-highlight-c953.html"),
            "vsc" to listOf("https://vsc9.vip"),
            "colatv" to listOf("https://api.colatv88xd.cc"),
            "multiFeed" to listOf(
                "https://pub-5ead3f4154b54b7d8fb7e59d5ce390d1.r2.dev/feed-3ccb7e91b69cd9d3.json",
                "https://kienplayer.vercel.app/api/feed_722261547624"
            )
        )
    }
}

data class SectionRow(
    val title: String,
    val items: List<FootballItem>
)

data class FeedResult(
    val matches: List<FootballItem>,
    val highlights: List<FootballItem>,
    val sourceLabel: String
)
