package com.iptv.bongda.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigAndExtraFeedTest {

    @Test
    fun parseConfig_overridesDomainsAndFiltersDisabledAndExtraFeeds() {
        val raw = """
            {
              "version": 3,
              "disabledProviders": ["HighLight 24h"],
              "domains": {
                "xoilac": ["https://xoilac-new.tv", "https://xoilac2.tv"],
                "onplusApi": ["https://api.example.vn/events"]
              },
              "extraFeeds": [
                { "name": "Cup C1 M3U", "type": "m3u", "url": "https://example.com/c1.m3u", "enabled": true },
                { "name": "Disabled Feed", "type": "json", "url": "https://example.com/off.json", "enabled": false }
              ]
            }
        """.trimIndent()

        val cfg = RemoteConfigManager.parseConfig(raw)
        assertEquals(3, cfg.version)
        assertTrue("highlight 24h" in cfg.disabledProviders)
        assertEquals(listOf("https://xoilac-new.tv", "https://xoilac2.tv"), cfg.urlsFor("xoilac"))
        assertEquals(listOf("https://api.example.vn/events/"), cfg.urlsFor("onplusApi"))
        assertEquals(1, cfg.extraFeeds.size)
        assertEquals("Cup C1 M3U", cfg.extraFeeds[0].name)
    }

    @Test
    fun parseM3u_extractsHeadersGroupAndStreamType() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="Premier League" tvg-logo="https://img/logo.png", Arsenal vs Chelsea
            #EXTVLCOPT:http-user-agent=CustomUA/1.0
            #EXTVLCOPT:http-referrer=https://ref.example/
            https://cdn.example/live/stream.m3u8
            #EXTINF:-1 group-title="Highlight Cup", Real vs Barca
            https://cdn.example/vod/match.mp4
        """.trimIndent()

        val items = ExtraFeedParser.parseM3u("Extra Test", m3u)
        assertEquals(2, items.size)

        assertEquals("Arsenal vs Chelsea", items[0].title)
        assertEquals("live", items[0].type)
        assertTrue(items[0].isLive)
        assertEquals("hls", items[0].directStreams[0].type)
        assertEquals("CustomUA/1.0", items[0].directStreams[0].headers["User-Agent"])
        assertEquals("https://ref.example/", items[0].directStreams[0].headers["Referer"])

        assertEquals("Real vs Barca", items[1].title)
        assertEquals("highlight", items[1].type)
        assertEquals("mp4", items[1].directStreams[0].type)
    }

    @Test
    fun parseJsonFeed_supportsMatchesAndHighlightsObject() {
        val json = """
            {
              "matches": [
                {
                  "id": "custom:1",
                  "title": "MU vs Liverpool",
                  "league": "EPL",
                  "isLive": true,
                  "streams": [
                    { "label": "HD", "url": "https://cdn.example/mu.flv", "type": "flv", "headers": { "Referer": "https://mu.test/" } }
                  ]
                }
              ],
              "highlights": [
                {
                  "title": "Top Goals",
                  "type": "highlight",
                  "url": "https://cdn.example/hl.m3u8"
                }
              ]
            }
        """.trimIndent()

        val items = ExtraFeedParser.parseJsonFeed("MyJSON", json)
        assertEquals(2, items.size)
        assertEquals("MU vs Liverpool", items[0].title)
        assertEquals("flv", items[0].directStreams[0].type)
        assertEquals("https://mu.test/", items[0].directStreams[0].headers["Referer"])
        assertEquals("Top Goals", items[1].title)
        assertEquals("hls", items[1].directStreams[0].type)
    }
}
