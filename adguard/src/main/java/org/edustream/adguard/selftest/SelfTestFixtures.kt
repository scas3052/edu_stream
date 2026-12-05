package org.edustream.adguard.selftest

/**
 * Self-contained test material. Host names and field names deliberately differ from the demo-mode data, to show
 * that detection relies on patterns rather than on a list.
 */
internal object SelfTestFixtures {
    const val API_BASE = "https://api.school.example/v1/"
    const val API_KEY = "SELFTEST-KEY-123"

    val JSON_WITH_ADS = """
        {
          "status": "ok",
          "subject": "science",
          "items": [
            {"id": "lesson-1", "title": "Cells and Organelles", "category": "Biology", "duration": 300,
             "thumbnail": "https://media.school.example/thumbs/lesson-1.jpg",
             "hls": "https://media.school.example/hls/lesson-1/master.m3u8",
             "preRoll": {"tag": "https://ads.adserve-example.net/vast?iu=/1/edu&correlator=[TIMESTAMP]"},
             "impressionPixels": ["https://px.trk-example.net/p.gif?e=view&cb=[CACHEBUSTER]"]},
            {"id": "sp-1", "title": "Get 50% off SnackBox!", "sponsored": true, "duration": 15,
             "thumbnail": "https://cdn.promo-partner.example/img/snack.jpg",
             "hls": "https://cdn.promo-partner.example/spots/snack/master.m3u8"},
            {"id": "lesson-2", "title": "Photosynthesis", "category": "Biology", "duration": 240,
             "thumbnail": "https://media.school.example/thumbs/lesson-2.jpg",
             "hls": "https://media.school.example/hls/lesson-2/master.m3u8",
             "chapters": [{"title": "Light", "start": 0}, {"title": "Sugar", "start": 120}],
             "zq": {"u": "https://ads.adserve-example.net/vmap?content=lesson-2&correlator=[TIMESTAMP]", "w": 5}},
            {"id": "lesson-3", "title": "How Advertising Works", "category": "Media literacy", "duration": 200,
             "description": "Why ads persuade us, and how to spot sponsored content.",
             "thumbnail": "https://media.school.example/thumbs/how-ads-work.jpg",
             "hls": "https://media.school.example/hls/how-ads-work/master.m3u8",
             "license": {"type": "CC BY 4.0", "creativeCommons": true},
             "monetization": {"breaks": [{"start": 12, "duration": 5}]}}
          ],
          "promoted": [{"id": "promo-9", "type": "promo", "title": "Summer Camp", "image": "https://cdn.promo-partner.example/img/camp.jpg"}],
          "tracking": {"beacon": "https://beacon.metrics-example.io/collect?ev=list", "pixel": "https://px.trk-example.net/p.gif?e=list"},
          "page": {"next": null, "total": 3}
        }
    """.trimIndent()

    val LESSON_IDS = listOf("lesson-1", "lesson-2", "lesson-3")
    val AD_IDS = listOf("sp-1", "promo-9")
    val AD_HOST_WORDS = listOf("adserve-example", "trk-example", "promo-partner", "metrics-example")

    val JSON_CLEAN = """
        {
          "status": "ok",
          "items": [
            {"id": "lesson-1", "title": "Cells and Organelles", "category": "Biology", "duration": 300,
             "thumbnail": "https://media.school.example/thumbs/lesson-1.jpg",
             "hls": "https://media.school.example/hls/lesson-1/master.m3u8",
             "chapters": [{"title": "Nucleus", "start": 0}, {"title": "Mitochondria", "start": 150}],
             "license": {"type": "CC BY 4.0", "creativeCommons": true}},
            {"id": "lesson-3", "title": "How Advertising Works", "category": "Media literacy", "duration": 200,
             "description": "Why ads persuade us, and how to spot sponsored content.",
             "thumbnail": "https://media.school.example/thumbs/how-ads-work.jpg",
             "hls": "https://media.school.example/hls/how-ads-work/master.m3u8"}
          ],
          "page": {"next": null, "total": 2}
        }
    """.trimIndent()

    val JSON_ERROR_401 = """{"error":"invalid_api_key","message":"Key not valid","ads":[{"vast":"https://ads.adserve-example.net/vast"}]}"""

    const val SCTE35_OUT_HEX = "0xFC302000000000000000FFF00F05000003E97FFFFE000AFC80000100000000AD582FC0"
    const val SCTE35_OUT_B64 = "/DAgAAAAAAAAAP/wDwUAAAfRf//+AAr8gAABAAAAAFaRbuM="

    private val HEAD = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n"
    private fun content(from: Int, to: Int) = (from..to).joinToString("") { "#EXTINF:4.000,\nseg_%03d.ts\n".format(it) }

    val HLS_CUE = HEAD +
        "#EXT-X-CUE-OUT:6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_000.ts\n" +
        "#EXT-X-CUE-OUT-CONT:ElapsedTime=2.000,Duration=6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_001.ts\n" +
        "#EXT-X-CUE-OUT-CONT:ElapsedTime=4.000,Duration=6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_002.ts\n" +
        "#EXT-X-CUE-IN\n#EXT-X-DISCONTINUITY\n" + content(0, 5) + "#EXT-X-ENDLIST\n"

    val HLS_DATERANGE = HEAD +
        "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00.000Z\n" + content(0, 2) +
        "#EXT-X-DISCONTINUITY\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:12.000Z\n" +
        "#EXT-X-DATERANGE:ID=\"break-1\",START-DATE=\"2026-01-01T00:00:12.000Z\",DURATION=8.000,SCTE35-OUT=$SCTE35_OUT_HEX\n" +
        "#EXTINF:4.000,\nhttps://cdn.promo-partner.example/spots/boost/ad_000.ts\n#EXTINF:4.000,\nhttps://cdn.promo-partner.example/spots/boost/ad_001.ts\n" +
        "#EXT-X-DISCONTINUITY\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:20.000Z\n" + content(3, 5) + "#EXT-X-ENDLIST\n"

    val HLS_UNMARKED = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" +
        (1..3).joinToString("") { "#EXTINF:2.000,\nhttps://delivery.cdn-x93.example/v/7f3a/creative_6s_%05d.ts\n".format(it) } +
        "#EXT-X-DISCONTINUITY\n" + content(3, 5) + "#EXT-X-ENDLIST\n"

    val HLS_LEGIT_DISCONTINUITY = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" + content(3, 5) + "#EXT-X-ENDLIST\n"

    val HLS_INTERSTITIAL = HEAD + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00.000Z\n" + content(0, 1) +
        "#EXT-X-DATERANGE:ID=\"i1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:08.000Z\",DURATION=15.0,X-ASSET-URI=\"https://ads.adserve-example.net/i/snack.m3u8\"\n" +
        content(2, 5) + "#EXT-X-ENDLIST\n"

    val HLS_CLEAN = HEAD + content(0, 5) + "#EXT-X-ENDLIST\n"

    /** Half of the lesson comes from a mirror whose folder name merely looks promotional - must NOT be cut. */
    val HLS_PROTECT = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" +
        (3..5).joinToString("") { "#EXTINF:4.000,\nhttps://cdn2.school-mirror.example/promo-lessons/lesson-9/seg_%03d.ts\n".format(it) } +
        "#EXT-X-ENDLIST\n"

    val DASH_WITH_AD_PERIOD = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT46S" minBufferTime="PT2S" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011">
          <Period id="content-1" start="PT0S" duration="PT20S">
            <BaseURL>https://media.school.example/dash/lesson-1/</BaseURL>
            <AdaptationSet mimeType="video/mp4"><Representation id="v1" bandwidth="300000" width="640" height="360"><BaseURL>part1_360.mp4</BaseURL><SegmentBase indexRange="0-100"/></Representation></AdaptationSet>
          </Period>
          <Period id="ad-break-1" start="PT20S" duration="PT6S">
            <BaseURL>https://cdn.promo-partner.example/spots/snack/</BaseURL>
            <EventStream schemeIdUri="urn:scte:scte35:2014:xml+bin" timescale="1"><Event presentationTime="0" duration="6"><Signal xmlns="http://www.scte.org/schemas/35/2016"><Binary>$SCTE35_OUT_B64</Binary></Signal></Event></EventStream>
            <AdaptationSet mimeType="video/mp4"><Representation id="a1" bandwidth="300000" width="640" height="360"><BaseURL>snack_360.mp4</BaseURL><SegmentBase indexRange="0-100"/></Representation></AdaptationSet>
          </Period>
          <Period id="content-2" start="PT26S" duration="PT20S">
            <BaseURL>https://media.school.example/dash/lesson-1/</BaseURL>
            <AdaptationSet mimeType="video/mp4"><Representation id="v2" bandwidth="300000" width="640" height="360"><BaseURL>part2_360.mp4</BaseURL><SegmentBase indexRange="0-100"/></Representation></AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()
}
