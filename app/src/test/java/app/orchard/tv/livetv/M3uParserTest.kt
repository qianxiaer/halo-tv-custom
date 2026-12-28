package app.orchard.tv.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    @Test
    fun parsesExtM3uAggregatesCctvLinesAndFiltersPlaceholders() {
        val sample = """
            #EXTM3U
            #EXTINF:-1 group-title="更新时间",2026-08-27
            http://example.com/notice.m3u8
            #EXTINF:-1 group-title="卫视频道",湖南卫视
            http://example.com/hunan.m3u8
            #EXTINF:-1 tvg-logo="https://img/c5p.png" group-title="体育",CCTV-5+ (1080p)
            http://example.com/cctv5p.m3u8
            #EXTINF:-1 group-title="央视频道",CCTV1
            http://example.com/cctv1-a.m3u8
            #EXTINF:-1 group-title="央视频道",CCTV-1 HD
            http://example.com/cctv1-b.m3u8
            #EXTINF:-1 group-title="央视频道",CCTV-1
            http://example.com/cctv1-a.m3u8
            #EXTINF:-1 group-title="央视频道",CCTV-13
            rtmp://example.com/ignored
            #EXTINF:-1 group-title="央视频道",CCTV-4K
            https://example.com/cctv4k.m3u8
        """.trimIndent()

        val groups = M3uParser.parse(sample)
        assertEquals(listOf("央视频道", "卫视频道"), groups.map { it.name })

        val cctvChannels = groups[0].channels
        assertEquals(listOf("CCTV-1", "CCTV-5+", "CCTV-4K"), cctvChannels.map { it.name })
        assertEquals(
            listOf("http://example.com/cctv1-a.m3u8", "http://example.com/cctv1-b.m3u8"),
            cctvChannels[0].urls,
        )
        assertTrue(cctvChannels.none { it.name.contains("2026") || it.name == "CCTV-13" })
    }

    @Test
    fun parsesTxtGenreFormat() {
        val sample = """
            央视频道,#genre#
            CCTV-1,http://1.2.3.4/1.m3u8
            CCTV-2,http://1.2.3.4/2.m3u8
            CCTV-1,http://5.6.7.8/1.m3u8
            卫视频道,#genre#
            浙江卫视,http://1.2.3.4/zj.m3u8
        """.trimIndent()

        val groups = M3uParser.parse(sample)
        assertEquals(2, groups.size)
        assertEquals("央视频道", groups[0].name)
        assertEquals(2, groups[0].channels[0].urls.size)
        assertEquals("卫视频道", groups[1].name)
        assertEquals("浙江卫视", groups[1].channels[0].name)
    }
}
