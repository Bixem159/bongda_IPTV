package com.iptv.bongda.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Highlight24ParserTest {

    @Test
    fun parseHighlights_usesH3TitleAltAndRealPosterNotLazyPlaceholder() {
        val html = """
            <article class="cate-24h-foot-box-live-news-hightl-big" id="box_tin_noi_bat1820092">
              <figure class="cate-24h-foot-box-live-news-hightl-big-img pos-rel">
                <a href="https://www.24h.com.vn/bong-da/video-bong-da-real-avila-real-madrid-doat-ve-nhe-nhang-cup-nha-vua-c48a1820092.html">
                  <img src="data:image/gif;base64,R0lGODlhAQABAAAAACH5BAEKAAEALAAAAAABAAEAAAICTAEAOw=="
                       data-original="https://cdn.24h.com.vn/upload/4-2026/images/2026-12-18/real-avila.jpg"
                       alt="Video bóng đá Real Avila - Real Madrid: Đoạt vé nhẹ nhàng (Cúp nhà Vua)">
                </a>
              </figure>
              <h3>Video bóng đá Real Avila - Real Madrid: Đoạt vé nhẹ nhàng (Cúp nhà Vua)</h3>
            </article>
            <article class="cate-24h-foot-home-latest-list__box d-flex margin-bottom-20">
              <figure class="cate-24h-foot-home-latest-list__ava pos-rel">
                <a href="https://www.24h.com.vn/bong-da/video-bong-da-cong-an-ha-noi-hai-phong-toi-do-van-toan-dinh-bac-thang-hoa-v-league-c48a1820067.html">
                  <img src="data:image/gif;base64,AAAA"
                       data-original="https://cdn.24h.com.vn/upload/4-2026/images/2026-12-17/cahn-hp.jpg"
                       alt="Video bóng đá Công an Hà Nội - Hải Phòng: Tội đồ Văn Toản, Đình Bắc thăng hoa (V-League)">
                </a>
              </figure>
            </article>
        """.trimIndent()

        val items = Highlight24Parser.parseHighlights(html)
        assertEquals(2, items.size)

        val first = items[0]
        assertEquals("HighLight 24h", first.provider)
        assertEquals("highlight", first.type)
        assertEquals("Real Avila - Real Madrid: Đoạt vé nhẹ nhàng", first.title)
        assertEquals("Cúp nhà Vua", first.league)
        assertEquals("Real Avila", first.homeTeam)
        assertEquals("Real Madrid", first.awayTeam)
        assertEquals("https://cdn.24h.com.vn/upload/4-2026/images/2026-12-18/real-avila.jpg", first.poster)
        assertTrue(first.id.startsWith("hl24:"))
        assertTrue(first.target.contains("video-bong-da-real-avila-real-madrid"))

        val second = items[1]
        assertEquals("Công an Hà Nội - Hải Phòng: Tội đồ Văn Toản, Đình Bắc thăng hoa", second.title)
        assertEquals("V-League", second.league)
        assertEquals("Công an Hà Nội", second.homeTeam)
        assertEquals("Hải Phòng", second.awayTeam)
        assertEquals("https://cdn.24h.com.vn/upload/4-2026/images/2026-12-17/cahn-hp.jpg", second.poster)
    }
}
