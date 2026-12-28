package app.orchard.tv.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFilterTest {

    @Test
    fun extractHostStripsPortAndLowercases() {
        assertEquals("74.91.26.218", StreamFilter.extractHost("http://74.91.26.218:82/live/cctv1hd.m3u8"))
        assertEquals("live.example.com", StreamFilter.extractHost("HTTPS://Live.Example.COM/hls/stream.m3u8?a=1"))
        assertNull(StreamFilter.extractHost(""))
    }

    @Test
    fun filterGroupsBlocksHostAcrossChannelsAndPromotesPreferredLine() {
        val groups = listOf(
            LiveGroup(
                name = "央视频道",
                channels = listOf(
                    LiveChannel(
                        name = "CCTV-1",
                        group = "央视频道",
                        logo = null,
                        urls = listOf(
                            "http://1.1.1.1:82/ad.m3u8",
                            "http://2.2.2.2/good1.m3u8",
                            "http://3.3.3.3/best1.m3u8",
                        ),
                    ),
                    LiveChannel(
                        name = "CCTV-9",
                        group = "央视频道",
                        logo = null,
                        urls = listOf("http://1.1.1.1:82/cctv9.m3u8"),
                    ),
                ),
            ),
            LiveGroup(
                name = "广告组",
                channels = listOf(
                    LiveChannel(
                        name = "购物台",
                        group = "广告组",
                        logo = null,
                        urls = listOf("http://1.1.1.1:82/shop.m3u8"),
                    ),
                ),
            ),
        )

        val filtered = StreamFilter.filterGroups(
            groups = groups,
            blockedHosts = setOf("1.1.1.1"),
            preferredUrls = mapOf("CCTV-1" to "http://3.3.3.3/best1.m3u8"),
        )

        assertEquals(1, filtered.size)
        assertEquals("央视频道", filtered[0].name)
        assertEquals(listOf("CCTV-1"), filtered[0].channels.map { it.name })
        assertEquals(
            listOf("http://3.3.3.3/best1.m3u8", "http://2.2.2.2/good1.m3u8"),
            filtered[0].channels[0].urls,
        )
    }

    @Test
    fun detectsSuspiciousVodAndDiscontinuityPlaylists() {
        val normalLive = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg_1.ts
        """.trimIndent()
        assertFalse(StreamFilter.isSuspiciousPlaylist(normalLive))

        val masterLive = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2000000
            1080p.m3u8
        """.trimIndent()
        assertFalse(StreamFilter.isSuspiciousPlaylist(masterLive))

        val vodAd = """
            #EXTM3U
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:10.0,
            ad_0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(StreamFilter.isSuspiciousPlaylist(vodAd))

        val discontinuityAd = """
            #EXTM3U
            #EXTINF:5.0,
            pre_ad.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:10.0,
            main.ts
        """.trimIndent()
        assertTrue(StreamFilter.isSuspiciousPlaylist(discontinuityAd))
    }
}
