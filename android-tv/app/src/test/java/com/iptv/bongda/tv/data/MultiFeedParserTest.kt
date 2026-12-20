package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class MultiFeedParserTest {

    private val vnTz = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    private fun vnEpoch(dateTime: String): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = vnTz }
            .parse(dateTime)!!.time / 1000L

    @Test
    fun parse_skipsTvAndKhogaAndPreservesHeadersAndSports() {
        val nowSec = vnEpoch("2026-12-20 14:00:00")
        val json = """
            {
              "generated_at": "2026-12-20T14:00:00+07:00",
              "providers": [
                {
                  "id": "m3u-playlist",
                  "name": "Truyền Hình",
                  "groups": [{"name": "VTV", "channels": [{"id": "tv1", "name": "VTV1", "is_live": true, "sources": [{"contents": [{"streams": [{"name": "Live", "remote_data": {"url": "https://tv/1.m3u8"}}]}]}]}]}]
                },
                {
                  "id": "khoga",
                  "name": "Khô Gà TV",
                  "groups": [{"name": "Đang Phát Trực Tiếp", "channels": [{"id": "kg1", "name": "A vs B", "is_live": true, "sources": [{"contents": [{"streams": [{"name": "HD", "remote_data": {"url": "https://kg/1.m3u8"}}]}]}]}]}]
                },
                {
                  "id": "s8tv",
                  "name": "S8 TV",
                  "groups": [{
                    "name": "Đang Phát Trực Tiếp (1 trận)",
                    "channels": [{
                      "id": "s8-1",
                      "name": "Sydney FC Women vs Central Coast Mariners Women",
                      "home_team": "Sydney FC Women",
                      "away_team": "Central Coast Mariners Women",
                      "subtitle": "Australia W-League • 2026-12-20T13:00:00",
                      "match_time": "13:00",
                      "sport": "football",
                      "is_live": true,
                      "sources": [{"contents": [{"streams": [{
                        "name": "S8 TV",
                        "remote_data": {
                          "url": "https://hls.lauthaitv.cc/live/syd/index.m3u8",
                          "headers": {"Referer": "https://s8tv029.com/", "Origin": "https://s8tv029.com"}
                        }
                      }]}]}]
                    }]
                  }]
                },
                {
                  "id": "xoigac",
                  "name": "Xôi Gấc TV",
                  "groups": [{
                    "name": "Đang Phát Trực Tiếp (2 trận)",
                    "channels": [
                      {
                        "id": "xg-stale",
                        "name": "Fake Live No Stream",
                        "subtitle": "A-League • 2026-12-20 15:00:00",
                        "sport": "football",
                        "is_live": true,
                        "sources": []
                      },
                      {
                        "id": "xg-far",
                        "name": "Far Future Match",
                        "subtitle": "La Liga • 2026-12-28 20:00:00",
                        "sport": "football",
                        "is_live": false,
                        "sources": []
                      }
                    ]
                  }]
                },
                {
                  "id": "giovang",
                  "name": "Giờ Vàng TV",
                  "groups": [{
                    "name": "Đang Phát Trực Tiếp (1 trận)",
                    "channels": [{
                      "id": "gv-1",
                      "name": "Anyang vs Daegu",
                      "subtitle": "Korea Basketball League • 12:00:00 • 20-12-2026",
                      "sport": "basketball",
                      "is_live": true,
                      "sources": [{"contents": [{"streams": [{"name": "Mason", "remote_data": {"url": "https://gv/live.m3u8"}}]}]}]
                    }]
                  }]
                }
              ]
            }
        """.trimIndent()

        val items = MultiFeedParser.parse(json, nowSec = nowSec)
        assertEquals(3, items.size)
        assertTrue(items.none { it.provider == "Truyền Hình" || it.provider == "Khô Gà TV" })
        assertTrue(items.none { it.title == "Far Future Match" })

        val s8 = items.first { it.id == "kp:s8tv:s8-1" }
        assertTrue(s8.isLive)
        assertEquals(SportType.FOOTBALL.id, s8.sport)
        assertEquals("Australia W-League", s8.league)
        assertEquals(vnEpoch("2026-12-20 13:00:00"), s8.startTimeEpochSec)
        assertEquals("https://s8tv029.com/", s8.directStreams[0].headers["Referer"])
        assertEquals("https://s8tv029.com", s8.directStreams[0].headers["Origin"])

        val stale = items.first { it.id == "kp:xoigac:xg-stale" }
        assertFalse(stale.isLive) // no playable stream URL => must not pollute LIVE

        val gv = items.first { it.id == "kp:giovang:gv-1" }
        assertTrue(gv.isLive)
        assertEquals(SportType.BASKETBALL.id, gv.sport)
        assertEquals("Korea Basketball League", gv.league)
        assertEquals("Mason", gv.commentator)
        assertEquals(vnEpoch("2026-12-20 12:00:00"), gv.startTimeEpochSec)
    }

    @Test
    fun parseKickoffEpochSec_handlesAllSubtitleFormats() {
        val nowSec = vnEpoch("2026-12-20 14:00:00")
        assertEquals(vnEpoch("2026-12-20 13:00:00"), MultiFeedParser.parseKickoffEpochSec("W-League • 2026-12-20T13:00:00", "", nowSec))
        assertEquals(vnEpoch("2026-12-20 13:00:00"), MultiFeedParser.parseKickoffEpochSec("W-League • 2026-12-20 13:00:00", "", nowSec))
        assertEquals(vnEpoch("2026-12-20 12:00:00"), MultiFeedParser.parseKickoffEpochSec("JFL • 12:00 2026-12-20", "", nowSec))
        assertEquals(vnEpoch("2026-12-20 12:00:00"), MultiFeedParser.parseKickoffEpochSec("KBL • 12:00:00 • 20-12-2026", "", nowSec))
        assertEquals(vnEpoch("2026-12-20 11:05:00"), MultiFeedParser.parseKickoffEpochSec("SV.League • 11:05 - 20/12", "", nowSec))
        assertEquals(vnEpoch("2026-12-20 13:00:00"), MultiFeedParser.parseKickoffEpochSec("A vs B lúc 13:00 ngày 20/12/2026", "", nowSec))
    }

    @Test
    fun mapSport_mapsEsportsAndOtherSports() {
        assertEquals(SportType.ESPORTS.id, MultiFeedParser.mapSport("lol", ""))
        assertEquals(SportType.ESPORTS.id, MultiFeedParser.mapSport("dota2", ""))
        assertEquals(SportType.ESPORTS.id, MultiFeedParser.mapSport("csgo", ""))
        assertEquals(SportType.ESPORTS.id, MultiFeedParser.mapSport("esport", ""))
        assertEquals(SportType.OTHER.id, MultiFeedParser.mapSport("combat", ""))
        assertEquals(SportType.OTHER.id, MultiFeedParser.mapSport("rugby", ""))
        assertEquals(SportType.VOLLEYBALL.id, MultiFeedParser.mapSport("volleyball", ""))
    }

    @Test
    fun merge_mergesMultiFeedProvidersWithDirectProvidersIntoOneCard() {
        val t0 = vnEpoch("2026-12-20 13:00:00")
        fun liveItem(id: String, prov: String, home: String, away: String) = FootballItem(
            id = id, provider = prov, type = "live", title = "$home vs $away",
            league = "Australia W-League", commentator = prov,
            homeTeam = home, awayTeam = away, homeLogo = "", awayLogo = "", poster = "",
            startTimeEpochSec = t0, isLive = true, target = id, sport = SportType.FOOTBALL.id
        )

        val merged = MatchMerger.merge(
            listOf(
                liveItem("kp:s8tv:1", "S8 TV", "Sydney FC Women", "Central Coast Mariners Women"),
                liveItem("kp:xoigac:2", "Xôi Gấc TV", "Sydney FC Women", "Central Coast Mariners Women"),
                liveItem("kp:sutbong:3", "Sút Bóng TV", "Sydney FC Women", "Central Coast Mariners Women"),
                liveItem("kp:gavang33:4", "Gà Vàng 33 TV", "Sydney FC Women", "Central Coast Mariners Women"),
                liveItem("vsc:5", "VSC", "Sydney Women", "CC Mariners (W)")
            )
        )
        assertEquals(1, merged.size)
        assertEquals(5, merged[0].sourceCount)
        assertEquals("VSC", merged[0].provider)
    }
}
