package com.iptv.bongda.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XoiLacParserTest {

    @Test
    fun formatClubName_respectsProperCaseAndUpperTokens() {
        assertEquals("Al Bukayriyah", XoiLacParser.formatClubName("al bukayriyah"))
        assertEquals("Jeddah Sports Club", XoiLacParser.formatClubName("Jeddah Sports Club"))
        assertEquals("QPR U21", XoiLacParser.formatClubName("qpr u21"))
        assertEquals("Gomora United FC", XoiLacParser.formatClubName("gomora united fc"))
        assertEquals("NWU Students", XoiLacParser.formatClubName("NWU Students"))
        assertEquals("Benfica U23", XoiLacParser.formatClubName("benfica u23"))
        assertEquals("Vasco da Gama", XoiLacParser.formatClubName("vasco da gama"))
        assertEquals("PT Prachuap FC", XoiLacParser.formatClubName("pt prachuap fc"))
    }

    @Test
    fun parseFootballCards_filtersOtherSportsAndExtractsLeagueTeamsStatusBlv() {
        val nowSec = 1797338000L
        val sampleHtml = """
            <script>var sport_times = {"football":"1797340185","tennis":"1797339766"};</script>
            <div class="grid-matches__item grid-matches__item-match match-football-item"
                 data-runtime="1797337200" data-status="3" data-sport="football">
                <a href="/truc-tiep/al-bukayriyah-vs-jeddah-sports-club-luc-1920-ngay-15-12-2026/"></a>
                <div class="grid-match__league"><span data-attr="KSA D1"> Hạng Nhất Saudi Arabia </span></div>
                <div class="team-logo-group-home-logo"><img src="https://img/home.png"></div>
                <div class="grid-match__team--home-name">Al Bukayriyah</div>
                <div class="team-logo-group-away-logo"><img src="https://img/away.png"></div>
                <div class="grid-match__team--away-name">Jeddah Sports Club</div>
                <div class="grid-match-item__footer-center">
                    <a href="/truc-tiep/al-bukayriyah-vs-jeddah-sports-club-luc-1920-ngay-15-12-2026/link/0" class="d-flex commentator"><span>RIO</span></a>
                </div>
                <div class="grid-match-item__footer-right"><a href="#" data-filter="commentator" class="commentator"><span>77</span></a></div>
            </div>
            <div class="grid-matches__item grid-matches__item-match match-tennis-item"
                 data-runtime="1797338500" data-status="1" data-sport="tennis">
                <a href="/truc-tiep/alice-tubello-vs-jil-teichmann-luc-1830-ngay-15-12-2026/"></a>
                <div class="grid-match__league"><span>WTA 125 Limoges</span></div>
                <div class="grid-match__team--home-name">Alice Tubello</div>
                <div class="grid-match__team--away-name">Jil Teichmann</div>
            </div>
            <div class="grid-matches__item grid-matches__item-match match-football-item"
                 data-runtime="1797344400" data-status="1" data-sport="football">
                <a href="/truc-tiep/qpr-u21-vs-swansea-city-u21-luc-2030-ngay-15-12-2026/"></a>
                <div class="grid-match__league"><span>ENG U21 League 2</span></div>
                <div class="grid-match__team--home-name">QPR U21</div>
                <div class="grid-match__team--away-name">Swansea City U21</div>
            </div>
            <div class="grid-matches__item grid-matches__item-match match-football-item"
                 data-runtime="1797330000" data-status="8" data-sport="football">
                <a href="/truc-tiep/finished-a-vs-finished-b-luc-1700-ngay-15-12-2026/"></a>
                <div class="grid-match__league"><span>Finished Cup</span></div>
                <div class="grid-match__team--home-name">Finished A</div>
                <div class="grid-match__team--away-name">Finished B</div>
            </div>
        """.trimIndent()

        assertEquals("1797340185", XoiLacParser.extractFootballSportTime(sampleHtml))

        val items = XoiLacParser.parseFootballCards(sampleHtml, "https://xoilacz.vip", nowSec)
        assertEquals(2, items.size)

        val liveItem = items[0]
        assertEquals("Al Bukayriyah vs Jeddah Sports Club", liveItem.title)
        assertEquals("Hạng Nhất Saudi Arabia", liveItem.league)
        assertEquals("RIO", liveItem.commentator)
        assertEquals(1, liveItem.altTargets.size)
        assertEquals("RIO", liveItem.altTargets[0].label)
        assertEquals("https://xoilacz.vip/truc-tiep/al-bukayriyah-vs-jeddah-sports-club-luc-1920-ngay-15-12-2026/link/0", liveItem.altTargets[0].target)
        assertTrue(liveItem.isLive)
        assertEquals("HT", liveItem.statusLabel)
        assertEquals("https://img/home.png", liveItem.homeLogo)
        assertEquals("https://img/away.png", liveItem.awayLogo)
        assertEquals("https://xoilacz.vip/truc-tiep/al-bukayriyah-vs-jeddah-sports-club-luc-1920-ngay-15-12-2026/", liveItem.target)

        val upcoming = items[1]
        assertEquals("QPR U21 vs Swansea City U21", upcoming.title)
        assertEquals("ENG U21 League 2", upcoming.league)
        assertFalse(upcoming.isLive)
        assertEquals("", upcoming.statusLabel)

        val sorted = items.sortedWith(AggregatorRepository.MATCH_TIME_ASC_COMPARATOR)
        assertEquals("Al Bukayriyah vs Jeddah Sports Club", sorted[0].title)
        assertEquals("QPR U21 vs Swansea City U21", sorted[1].title)
    }
}
