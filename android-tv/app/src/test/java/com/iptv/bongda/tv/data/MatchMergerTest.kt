package com.iptv.bongda.tv.data

import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SportType
import com.iptv.bongda.tv.model.StreamOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchMergerTest {

    private fun item(
        id: String,
        provider: String,
        home: String,
        away: String,
        startSec: Long,
        isLive: Boolean = true,
        sport: String = SportType.FOOTBALL.id,
        league: String = "Bóng đá",
        scoreText: String = "",
        statusLabel: String = "",
        commentator: String = "",
        homeLogo: String = "",
        awayLogo: String = "",
        directStreams: List<StreamOption> = emptyList(),
        type: String = "live"
    ) = FootballItem(
        id = id,
        provider = provider,
        type = type,
        title = "$home vs $away",
        league = league,
        commentator = commentator,
        homeTeam = home,
        awayTeam = away,
        homeLogo = homeLogo,
        awayLogo = awayLogo,
        poster = homeLogo,
        startTimeEpochSec = startSec,
        isLive = isLive,
        target = id,
        directStreams = directStreams,
        statusLabel = statusLabel,
        scoreText = scoreText,
        sport = sport
    )

    @Test
    fun merge_combinesSameMatchAcrossProvidersAndOrdersByPriority() {
        val t0 = 1797500000L
        val raw = listOf(
            item(
                id = "xoilac:1",
                provider = "Xôi Lạc",
                home = "Sydney FC Women",
                away = "Central Coast Mariners Women",
                startSec = t0 + 300,
                commentator = "BLV A",
                league = "A-League Women"
            ),
            item(
                id = "colatv:2",
                provider = "CoLaTv",
                home = "Sydney FC (W)",
                away = "CC Mariners (W)",
                startSec = t0,
                scoreText = "1-0",
                statusLabel = "LIVE",
                commentator = "BLV Teppy",
                directStreams = listOf(StreamOption("HLS", "https://cola/1.m3u8", "hls"))
            ),
            item(
                id = "vsc:3",
                provider = "VSC",
                home = "Sydney Women",
                away = "Central Coast Mariners (W)",
                startSec = t0 - 120,
                scoreText = "1-0",
                statusLabel = "42'",
                homeLogo = "https://img/sydney.png",
                awayLogo = "https://img/ccm.png",
                commentator = "Nhà Đài",
                directStreams = listOf(StreamOption("HD", "https://vsc/1.m3u8", "hls"))
            ),
            item(
                id = "socolive:4",
                provider = "SoCoLive",
                home = "Sydney (Nữ)",
                away = "CC Mariners Nữ",
                startSec = t0 + 60,
                commentator = "BLV B"
            )
        )

        val merged = MatchMerger.merge(raw)
        assertEquals(1, merged.size)

        val m = merged.first()
        assertEquals(4, m.sourceCount)
        assertEquals("VSC", m.provider)
        assertEquals("vsc:3", m.id)
        assertEquals(listOf("VSC", "SoCoLive", "CoLaTv", "Xôi Lạc"), m.distinctProviderNames)
        assertEquals("A-League Women", m.league)
        assertEquals("42'", m.statusLabel)
        assertEquals("1-0", m.scoreText)
        assertEquals("https://img/sydney.png", m.homeLogo)
        assertEquals("https://img/ccm.png", m.awayLogo)
        assertTrue(m.isLive)
        assertTrue(m.commentator.contains("Nhà Đài"))
    }

    @Test
    fun merge_doesNotMergeWomenWithMenOrU21WithSeniorOrDifferentSports() {
        val t0 = 1797500000L
        val raw = listOf(
            item("vsc:men", "VSC", "Sydney FC", "CC Mariners", t0, sport = SportType.FOOTBALL.id),
            item("vsc:women", "VSC", "Sydney FC Women", "CC Mariners Women", t0, sport = SportType.FOOTBALL.id),
            item("vsc:u21", "VSC", "Sydney FC U21", "CC Mariners U21", t0, sport = SportType.FOOTBALL.id),
            item("cola:bb", "CoLaTv", "Sydney FC", "CC Mariners", t0, sport = SportType.BASKETBALL.id)
        )

        val merged = MatchMerger.merge(raw)
        assertEquals(4, merged.size)
    }

    @Test
    fun merge_doesNotMergeManUtdWithManCityOrDifferentKickoffDays() {
        val t0 = 1797500000L
        val raw = listOf(
            item("a", "VSC", "Manchester United", "Arsenal", t0),
            item("b", "SoCoLive", "Manchester City", "Arsenal", t0),
            item("c", "CoLaTv", "Man Utd", "Arsenal", t0 + 86_400L)
        )

        val merged = MatchMerger.merge(raw)
        assertEquals(3, merged.size)
    }

    @Test
    fun merge_keepsHighlightsUntouchedAndSeparateFromLive() {
        val t0 = 1797500000L
        val raw = listOf(
            item("vsc:1", "VSC", "Arsenal", "Chelsea", t0, type = "live"),
            item("onp:1", "ON Plus", "Arsenal", "Chelsea", t0, type = "highlight")
        )

        val merged = MatchMerger.merge(raw)
        assertEquals(2, merged.size)
        assertEquals(1, merged.count { it.type == "live" })
        assertEquals(1, merged.count { it.type == "highlight" })
    }

    @Test
    fun detectSportFromText_identifiesAllSupportedSports() {
        assertEquals(SportType.FOOTBALL.id, MatchMerger.detectSportFromText("Bóng đá"))
        assertEquals(SportType.BASKETBALL.id, MatchMerger.detectSportFromText("Bóng rổ NBA"))
        assertEquals(SportType.VOLLEYBALL.id, MatchMerger.detectSportFromText("Bóng chuyền nữ"))
        assertEquals(SportType.TENNIS.id, MatchMerger.detectSportFromText("Quần vợt WTA"))
        assertEquals(SportType.ESPORTS.id, MatchMerger.detectSportFromText("E-sports Dota 2"))
        assertEquals(SportType.ESPORTS.id, MatchMerger.detectSportFromText("LMHT LCK"))
        assertEquals(SportType.OTHER.id, MatchMerger.detectSportFromText("Giải trí showbiz"))
    }

    @Test
    fun parsers_includeOtherSportsWhenRequested() {
        val colaJson = """
            {
              "code": "0000",
              "data": {
                "f1": {"matchId": "f1", "sportId": 1, "matchStatus": 2, "homeTeamName": "Arsenal", "awayTeamName": "Chelsea"},
                "b1": {"matchId": "b1", "sportId": 2, "matchStatus": 2, "homeTeamName": "Cairns", "awayTeamName": "Perth", "competitionName": "NBL"}
              }
            }
        """.trimIndent()
        val allCola = CoLaTvParser.parseMatches(colaJson, footballOnly = false)
        assertEquals(2, allCola.size)
        assertEquals(SportType.FOOTBALL.id, allCola.first { it.id == "colatv:f1" }.sport)
        assertEquals(SportType.BASKETBALL.id, allCola.first { it.id == "colatv:b1" }.sport)

        val xoiHtml = """
            <div class="grid-matches__item match-football-item" data-runtime="1797337200" data-status="2" data-sport="football">
              <a href="/truc-tiep/a-vs-b-luc-1900-ngay-15-12-2026/"></a>
              <div class="grid-match__team--home-name">Team A</div>
              <div class="grid-match__team--away-name">Team B</div>
            </div>
            <div class="grid-matches__item match-tennis-item" data-runtime="1797338000" data-status="1" data-sport="tennis">
              <a href="/truc-tiep/p1-vs-p2-luc-1930-ngay-15-12-2026/"></a>
              <div class="grid-match__league"><span>WTA 125</span></div>
              <div class="grid-match__team--home-name">Player 1</div>
              <div class="grid-match__team--away-name">Player 2</div>
            </div>
        """.trimIndent()
        val allXoi = XoiLacParser.parseAllCards(xoiHtml, "https://xoilacz.vip", 1797337500L)
        assertEquals(2, allXoi.size)
        assertEquals(SportType.FOOTBALL.id, allXoi[0].sport)
        assertEquals(SportType.TENNIS.id, allXoi[1].sport)
        assertFalse(allXoi[1].isLive)
    }
}
