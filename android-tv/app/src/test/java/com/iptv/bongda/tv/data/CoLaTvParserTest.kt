package com.iptv.bongda.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoLaTvParserTest {

    private val sampleJson = """
        {
          "code": "0000",
          "status": 0,
          "data": {
            "al-riyadh-vs-al-ittihad": {
              "matchId": "ezk96i32r36u1kn",
              "sportId": 1,
              "matchTime": 1797518700,
              "matchStatus": 2,
              "homeScore": [2, 2, 0, 0],
              "awayScore": [1, 1, 0, 0],
              "homeTeamName": "Al-Riyadh",
              "homeTeamLogo": "https://img.home.png",
              "awayTeamName": "Al-Ittihad FC",
              "awayTeamLogo": "https://img.away.png",
              "competitionName": "Saudi Pro League",
              "videoUrl": "https://live.example/main.m3u8",
              "anchorAppointmentVoList": [
                {
                  "nickName": "BLV POCARI",
                  "playStreamAddress": "https://live.example/pocari.flv",
                  "playStreamAddress2": "https://live.example/pocari.m3u8",
                  "servers": ["https://live.example/pocari-s1.m3u8"]
                }
              ]
            },
            "basketball-game": {
              "matchId": "b123",
              "sportId": 2,
              "matchTime": 1797518700,
              "matchStatus": 2,
              "homeTeamName": "Pacers",
              "awayTeamName": "Knicks"
            },
            "upcoming-game": {
              "matchId": "u456",
              "sportId": 1,
              "matchTime": 1797530400,
              "matchStatus": 1,
              "homeScore": [0, 0],
              "awayScore": [0, 0],
              "homeTeamName": "Andorra",
              "awayTeamName": "Tenerife",
              "competitionName": "La Liga 2"
            }
          }
        }
    """.trimIndent()

    @Test
    fun parseMatches_mapsFootballMatchAndAllStreamServers() {
        val items = CoLaTvParser.parseMatches(sampleJson)
        assertEquals(2, items.size)

        val live = items.first { it.id == "colatv:ezk96i32r36u1kn" }
        assertEquals("CoLaTv", live.provider)
        assertEquals("Al-Riyadh vs Al-Ittihad FC", live.title)
        assertEquals("Saudi Pro League", live.league)
        assertEquals("Al-Riyadh", live.homeTeam)
        assertEquals("Al-Ittihad FC", live.awayTeam)
        assertEquals("https://img.home.png", live.homeLogo)
        assertEquals("https://img.away.png", live.awayLogo)
        assertEquals("BLV POCARI", live.commentator)
        assertTrue(live.isLive)
        assertEquals("LIVE", live.statusLabel)
        assertEquals("2-1", live.scoreText)
        assertEquals(1797518700L, live.startTimeEpochSec)
        assertEquals("ezk96i32r36u1kn", live.target)

        assertEquals(4, live.directStreams.size)
        assertEquals("HLS", live.directStreams[0].label)
        assertEquals("https://live.example/main.m3u8", live.directStreams[0].url)
        assertEquals("hls", live.directStreams[0].type)
        assertEquals("BLV POCARI (FLV)", live.directStreams[1].label)
        assertEquals("https://live.example/pocari.flv", live.directStreams[1].url)
        assertEquals("flv", live.directStreams[1].type)
        assertEquals("BLV POCARI (HLS)", live.directStreams[2].label)
        assertEquals("https://live.example/pocari.m3u8", live.directStreams[2].url)
        assertEquals("BLV POCARI (HLS 1)", live.directStreams[3].label)
        assertEquals("hls", live.directStreams[3].type)
    }

    @Test
    fun parseMatches_filtersBasketballAndMarksUpcomingNotLive() {
        val items = CoLaTvParser.parseMatches(sampleJson)
        assertTrue(items.none { it.id == "colatv:b123" })

        val upcoming = items.first { it.id == "colatv:u456" }
        assertEquals("Andorra vs Tenerife", upcoming.title)
        assertFalse(upcoming.isLive)
        assertEquals("", upcoming.statusLabel)
        assertEquals("", upcoming.scoreText)
        assertTrue(upcoming.directStreams.isEmpty())
    }
}
