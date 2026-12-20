package com.iptv.bongda.tv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VscParserTest {

    private fun flightHtml(flight: String): String =
        "<script>self.__next_f.push([1,${JSONObject.quote(flight)}])</script>"

    @Test
    fun parseMatches_extractsTeamsLeagueStatusAndStreams() {
        val flight = """0:["${'$'}","div",null,{"matches":[""" +
            """{"matchId":"abc12345","date":"2026-12-17","time":"21:45","currentMinutes":null,"status":3,""" +
            """"home":{"name":"Al Riyadh","logo":"https://img/home.png"},""" +
            """"away":{"name":"Al Ittihad","logo":"https://img/away.png"},""" +
            """"homeScores":1,"awayScores":2,"league":{"name":"Saudi Pro League"},""" +
            """"lives":[{"commentator":"Lưu Bang","commentatorSource":"VSC",""" +
            """"link":"https://cdn.example/live/index.m3u8",""" +
            """"linkHls":"https://station.example/live/index.m3u8?token=1","linkFlv":""}]},""" +
            """{"matchId":"abc12345","id":null,"gameNo":1,"matchId2":"x","homeTeamName":"Al Riyadh","status":1}""" +
            """]}]"""
        val items = VscParser.parseMatches(flightHtml(flight))

        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("vsc:abc12345", item.id)
        assertEquals("VSC", item.provider)
        assertEquals("Al Riyadh vs Al Ittihad", item.title)
        assertEquals("Saudi Pro League", item.league)
        assertEquals("Lưu Bang", item.commentator)
        assertEquals("https://img/home.png", item.homeLogo)
        assertEquals("https://img/away.png", item.awayLogo)
        assertEquals("Al Riyadh", item.homeTeam)
        assertTrue(item.isLive)
        assertEquals("LIVE", item.statusLabel)
        assertEquals("1-2", item.scoreText)
        assertEquals(2, item.directStreams.size)
        assertEquals("Lưu Bang (VSC)", item.directStreams[0].label)
        assertEquals("https://cdn.example/live/index.m3u8", item.directStreams[0].url)
        assertEquals("hls", item.directStreams[0].type)
        assertEquals("Lưu Bang (VSC) HLS", item.directStreams[1].label)
        assertEquals("https://station.example/live/index.m3u8?token=1", item.directStreams[1].url)
        assertEquals(1797518700L, item.startTimeEpochSec)
    }

    @Test
    fun parseMatches_ignoresPredictionGameObjectsAndMarksUpcomingNotLive() {
        val flight = """0:["${'$'}","div",null,{"banner":""" +
            """[{"matchId":"up123456","date":"2026-12-20","time":"23:30","currentMinutes":null,"status":1,""" +
            """ "home":{"name":"Arsenal","logo":"h.png"},"away":{"name":"Man United","logo":"a.png"},    "homeScores":0,"awayScores":0}]""" +
            ""","prediction":[{"id":null,"gameNo":14,"matchId":"up123456","matchTime":"2026-12-20T16:30:00Z",""" +
            """"homeTeamName":"Arsenal","status":1}]}]"""
        val items = VscParser.parseMatches(flightHtml(flight))

        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("Arsenal vs Man United", item.title)
        assertFalse(item.isLive)
        assertEquals("Bóng đá", item.league)
        assertTrue(item.directStreams.isEmpty())
        assertEquals(1797784200L, item.startTimeEpochSec)
    }
}
