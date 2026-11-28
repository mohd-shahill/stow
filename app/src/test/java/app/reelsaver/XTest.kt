package app.reelsaver

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures in resources/x are X syndication answers saved on 2026-11-28, trimmed to the media fields. */
class XTest {

    private fun fixture(name: String) = JSONObject(javaClass.getResource("/x/$name.json")!!.readText())

    @Test
    fun tokenMatchesJavaScript() {
        // Expected values from node: ((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')
        val expected = mapOf(
            "1600649710662213632" to "3vol7tqmapv",
            "1349794411333394432" to "39si5g9b29u",
            "1577855540407197696" to "3toz99oivuy",
            "1578353380363501568" to "3tqjk85bxqa",
            "657991469417025536" to "1lf52y9f4it",
            "20" to "6dq1a2xwd93",
            "1999999999999999999" to "4uj6o5owj98",
        )
        expected.forEach { (id, token) -> assertEquals("token for $id", token, syndicationToken(id)) }
    }

    @Test
    fun numberToStringMatchesJavaScript() {
        assertEquals("3vo.l7tqmapv", jsNumberToString("1600649710662213632".toDouble() / 1e15 * Math.PI, 36))
        assertEquals("0.000000006dq1a2xwd93", jsNumberToString("20".toDouble() / 1e15 * Math.PI, 36))
        assertEquals("z", jsNumberToString(35.0, 36))
    }

    @Test
    fun parsesLinks() {
        assertEquals("2077785645645209727", XLinks.parse("https://x.com/SpaceX/status/2077785645645209727?s=20")?.tweetId)
        assertEquals("1349794411333394432", XLinks.parse("look https://twitter.com/BrooklynNets/status/1349794411333394432")?.tweetId)
        assertEquals("123456789", XLinks.parse("https://twitter.com/i/web/status/123456789")?.tweetId)
        assertEquals("123456789", XLinks.parse("https://mobile.twitter.com/someone/status/123456789/video/1")?.tweetId)
        assertEquals("https://t.co/cG7XgiINOm", XLinks.parse("https://t.co/cG7XgiINOm")?.shortUrl)
        assertNull(XLinks.parse("https://www.instagram.com/reel/DgKnMHZzkDm/"))
        assertTrue(Links.parse("https://x.com/a/status/123456789") is PostLink.X)
        assertTrue(Links.parse("https://www.instagram.com/p/Df5WFYiJXmA/") is PostLink.Instagram)
    }

    @Test
    fun twoVideosBestQualityFirst() {
        val post = XPlanner.post(fixture("two_videos"), "1600649710662213632")
        assertEquals(2, post.videos)
        assertEquals("JocelynVLaidlaw", post.username)
        val choices = post.items[0].choices
        assertEquals(3, choices.size) // three MP4s; the HLS playlist isn't offered
        assertEquals(720, choices[0].width)
        assertEquals(1280, choices[0].height)
        assertEquals(2176000L, choices[0].bitrate)
        assertTrue(choices[0].fileUrl!!.contains("/720x1280/"))
        assertTrue(choices.zipWithNext().all { (a, b) -> a.width * a.height >= b.width * b.height })
    }

    @Test
    fun videoInsideCard() {
        val post = XPlanner.post(fixture("card_video"), "1349794411333394432")
        assertEquals(1, post.videos)
        assertEquals("1280×720", post.items[0].choices[0].resolution)
    }

    @Test
    fun photoAndVideo() {
        val post = XPlanner.post(fixture("photo_and_video"), "1577855540407197696")
        assertEquals(1, post.photos)
        assertEquals(1, post.videos)
        val photo = post.items.first { it.isPhoto }
        assertTrue(photo.photoUrl!!.endsWith("?format=jpg&name=orig"))
        assertEquals("1536×1920 photo", photo.photoQuality)
        assertEquals("720×900", post.items.first { !it.isPhoto }.choices[0].resolution)
    }

    @Test
    fun ownMediaBeatsQuotedPost() {
        val post = XPlanner.post(fixture("quoted_video"), "1578353380363501568")
        assertEquals("DavidToons_", post.username)
        assertEquals(1, post.videos)
        assertEquals("720×720", post.items[0].choices[0].resolution)
    }

    @Test
    fun tombstoneAndEmptyAnswersFail() {
        val removed = XExtractor.parse(fixture("tombstone"), "657991469417025536")
        assertTrue(removed is XExtractor.Result.Failure)
        assertTrue((removed as XExtractor.Result.Failure).message.startsWith("X says:"))
        assertTrue(XExtractor.parse(JSONObject("{}"), "1") is XExtractor.Result.Failure)
    }

    @Test
    fun audioOnlySkipsPhotosAndUsesBestFile() {
        val post = XPlanner.post(fixture("photo_and_video"), "1577855540407197696")
        val plan = post.resolve(Format.AUDIO, null, "ua")
        assertEquals(1, plan.entries.size)
        val audio = plan.entries[0]
        assertTrue(audio.audioOnly)
        assertNotNull(audio.progressiveUrl)
        assertTrue(audio.progressiveUrl!!.contains("/720x900/")) // sound taken from the best MP4
        assertEquals("1 audio file", plan.summary)
    }

    @Test
    fun pickedQualityAppliesToEveryVideo() {
        val post = XPlanner.post(fixture("two_videos"), "1600649710662213632")
        val picked = post.firstVideo!!.choices[1] // 480x852
        val plan = post.resolve(Format.VIDEO, picked, "ua")
        assertEquals(2, plan.entries.size)
        plan.entries.forEach { assertTrue(it.progressiveUrl!!.contains("/480x852/")) }
        assertEquals("2 videos", plan.summary)
    }

    @Test
    fun bestWhenNothingPicked() {
        val plan = XPlanner.post(fixture("photo_and_video"), "1577855540407197696").resolve(Format.VIDEO, null, "ua")
        assertEquals("1 photo and 1 video", plan.summary)
        assertTrue(plan.entries.first { !it.isPhoto }.progressiveUrl!!.contains("/720x900/"))
    }
}
