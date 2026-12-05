package org.edustream.app

import org.edustream.app.data.youtube.HistoryEntry
import org.edustream.app.data.youtube.Recommender
import org.edustream.app.data.youtube.YtVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommenderTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun video(id: String, title: String, channel: String, views: Long = 1_000) =
        YtVideo(id = id, title = title, channelId = channel, channel = channel, viewCount = views)

    @Test
    fun recentWatchesOutweighOldOnes() {
        val history = listOf(
            HistoryEntry(video("a", "Physics", "chanA"), now),
            HistoryEntry(video("b", "Cooking pasta", "chanB"), now - 60 * day),
        )
        val profile = Recommender.profile(history, now)
        assertEquals(listOf("chanA"), profile.topChannels(1))
        assertEquals("physics", profile.topKeywords(1).first())
    }

    @Test
    fun ranksMatchingVideosFirstAndDropsWatchedOnes() {
        val watched = video("w", "Photosynthesis explained", "bio")
        val profile = Recommender.profile(listOf(HistoryEntry(watched, now)), now)
        val ranked = Recommender.rank(
            listOf(
                video("w", "Photosynthesis explained", "bio"),
                video("popular", "Celebrity gossip", "other", views = 50_000_000),
                video("match", "Photosynthesis in depth", "bio"),
            ),
            profile, exclude = setOf("w"), nowMs = now,
        )
        assertEquals(listOf("match", "popular"), ranked.map { it.id })
    }

    @Test
    fun noChannelFillsTheTopOfTheFeed() {
        val profile = Recommender.profile(listOf(HistoryEntry(video("w", "Algebra basics", "math"), now)), now)
        val candidates = (1..5).map { video("m$it", "Algebra part $it", "math") } + video("o", "Algebra for kids", "other")
        val ranked = Recommender.rank(candidates, profile, emptySet(), now)
        assertTrue(ranked.take(4).any { it.channelId == "other" })
        assertFalse(ranked.take(3).all { it.channelId == "other" })
        assertEquals(6, ranked.size)
    }
}
