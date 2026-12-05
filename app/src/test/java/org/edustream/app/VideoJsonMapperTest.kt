package org.edustream.app

import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.edustream.adguard.AdGuard
import org.edustream.adguard.net.RequestPurpose
import org.edustream.app.data.VideoJsonMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app reads the demo backend's responses correctly - raw, and after the ad blocker cleaned them. */
class VideoJsonMapperTest {
    private val base = "https://api.edustream.mock/v1/".toHttpUrl()
    private fun asset(p: String) = File("src/main/assets/mock/$p").readText()
    private val rules by lazy { File("../adguard/src/main/assets/adguard/rules.json").readText() }

    /** Sends a body through the real ad blocker interceptor (as the app does) and returns what the app receives. */
    private fun throughAdBlocker(body: String): String {
        val guard = AdGuard.createForTesting(rules).also { it.setApiBaseUrl(base.toString()) }
        val fake = Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(body.toResponseBody("application/json".toMediaTypeOrNull())).build()
        }
        val client = OkHttpClient.Builder().addInterceptor(guard.interceptor).addInterceptor(fake).build()
        val req = Request.Builder().url(base.resolve("videos")!!).tag(RequestPurpose::class.java, RequestPurpose.API).build()
        return client.newCall(req).execute().use { it.body!!.string() }
    }

    @Test
    fun rawScienceListContainsTheSponsoredItemTheBackendInjects() {
        val videos = VideoJsonMapper.parseCatalog(Json.parseToJsonElement(asset("api/science/videos.json")), base)
        assertTrue(videos.any { it.id == "sponsored-1" })
    }

    @Test
    fun cleanedScienceListHasExactlyTheLessons() {
        val cleaned = throughAdBlocker(asset("api/science/videos.json"))
        val videos = VideoJsonMapper.parseCatalog(Json.parseToJsonElement(cleaned), base)
        assertEquals(listOf("sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter", "sci-persuasion"), videos.map { it.id })
        val v = videos.first()
        assertEquals("Photosynthesis Basics", v.title)
        assertEquals("Biology", v.category)
        assertEquals(48_000L, v.durationMs)
        assertEquals("https://media.edustream.mock/hls/sci-photosynthesis/master.m3u8", v.streamUrl)
        assertEquals("application/x-mpegURL", v.streamMimeType)
        assertEquals("https://learn.edustream.mock/watch/sci-photosynthesis", v.shareUrl)
        assertEquals("Ms. Rivera", v.author)
        assertTrue(videos.any { it.title.contains("How Ads Work") })
    }

    @Test
    fun mathListWithDifferentFieldNamesIsUnderstood() {
        val cleaned = throughAdBlocker(asset("api/math/videos.json"))
        val videos = VideoJsonMapper.parseCatalog(Json.parseToJsonElement(cleaned), base)
        assertEquals(listOf("math-fractions", "math-pythagoras", "math-linear-equations"), videos.map { it.id })
        val f = videos.first()
        assertEquals(44_000L, f.durationMs)
        assertEquals("Fractions", f.category)
        assertEquals("Mr. Patel", f.author)
        assertEquals(1, f.captions.size)
    }

    @Test
    fun detailsBringCaptionsAndRelatedLessons() {
        val cleaned = throughAdBlocker(asset("api/science/video_sci-photosynthesis.json"))
        val d = VideoJsonMapper.parseDetails(Json.parseToJsonElement(cleaned), base, null)
        assertNotNull(d)
        assertEquals("sci-photosynthesis", d!!.video.id)
        assertEquals(listOf("en", "es"), d.video.captions.map { it.language })
        assertEquals(3, d.related.size)
        assertFalse(d.related.any { it.id.startsWith("sponsored") })
    }

    @Test
    fun mathDetailsWrappedInDataItem() {
        val cleaned = throughAdBlocker(asset("api/math/video_math-pythagoras.json"))
        val d = VideoJsonMapper.parseDetails(Json.parseToJsonElement(cleaned), base, null)!!
        assertEquals("math-pythagoras", d.video.id)
        assertEquals(setOf("math-fractions", "math-linear-equations"), d.related.map { it.id }.toSet())
    }

    @Test
    fun cleanListPassesUntouchedAndUsesAdFreeStreams() {
        val raw = asset("api/clean/videos.json")
        assertEquals(raw, throughAdBlocker(raw))
        val videos = VideoJsonMapper.parseCatalog(Json.parseToJsonElement(raw), base)
        assertTrue(videos.all { it.streamUrl!!.endsWith("master_clean.m3u8") })
    }
}
