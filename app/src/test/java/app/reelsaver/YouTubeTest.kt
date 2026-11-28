package app.reelsaver

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * resources/youtube/info.json is shaped like yt-dlp's -J answer for a YouTube video
 * (format ids, codecs and sizes as YouTube serves them: AAC/Opus audio, H.264/VP9/AV1 video, 360p to 2160p60).
 */
class YouTubeTest {

    private val info = JSONObject(javaClass.getResource("/youtube/info.json")!!.readText())

    @Test
    fun parsesLinks() {
        val id = "aqz-KE-bpKQ"
        listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtu.be/$id?si=abc123",
            "https://www.youtube.com/shorts/$id",
            "https://m.youtube.com/watch?v=$id&t=42",
            "https://music.youtube.com/watch?v=$id&list=RDAMVM",
            "https://www.youtube.com/watch?feature=share&v=$id",
            "https://www.youtube.com/live/$id?si=x",
            "Check this out https://youtu.be/$id",
        ).forEach { assertEquals(it, id, YouTubeLinks.parse(it)?.videoId) }
        assertNull(YouTubeLinks.parse("https://www.youtube.com/@somechannel"))
        assertTrue(Links.parse("https://youtu.be/$id") is PostLink.YouTube)
        assertEquals("https://www.youtube.com/watch?v=$id", YouTubeLinks.Target(id).url)
    }

    @Test
    fun oneChoicePerResolutionBestFirst() {
        val post = YouTubePlanner.post(info, "/data/info.json")
        assertEquals("aqz-KE-bpKQ", post.id)
        assertEquals("Some Channel", post.username)
        val choices = post.items.single().choices
        assertEquals(
            listOf("3840×2160", "2560×1440", "1920×1080", "1280×720", "1280×720", "640×360"),
            choices.map { it.resolution },
        )
        // VP9 wins at equal resolution (hardware-decoded on nearly every phone)
        assertEquals("VP9 60fps", choices[0].codec)
        assertEquals("315+bestaudio[ext=m4a]/315+bestaudio/315", choices[0].formatSpec)
        assertEquals("303+bestaudio[ext=m4a]/303+bestaudio/303", choices[2].formatSpec)
        // 720p comes in 60 and 30 fps: both offered, 60 first
        assertEquals("VP9 60fps", choices[3].codec)
        assertEquals("H.264", choices[4].codec)
        // bitrate includes the AAC sound
        assertEquals(18000_000L + 129_500L, choices[0].bitrate)
    }

    @Test
    fun skipsCodecsThePhoneCantPlay() {
        val noVp9 = YouTubePlanner.post(info, "/data/info.json") { !it.startsWith("vp09") }
        val choices = noVp9.items.single().choices
        assertEquals("AV1 60fps", choices[0].codec) // 2160p only exists as VP9 or AV1
        assertEquals("H.264 60fps", choices.first { it.resolution == "1920×1080" }.codec)
        assertTrue(choices.none { it.resolution == "2560×1440" }) // 1440p was VP9 only
    }

    @Test
    fun audioOnlyIsTheAacTrack() {
        val post = YouTubePlanner.post(info, "/data/info.json")
        val plan = post.resolve(Format.AUDIO, null, "ua")
        val entry = plan.entries.single()
        assertTrue(entry.audioOnly)
        assertEquals(YouTubePlanner.AUDIO_FORMAT, entry.ytFormat)
        assertEquals("/data/info.json", entry.ytInfoPath)
        assertEquals("AAC 129 kbps audio", entry.quality)
        assertEquals("1 audio file", plan.summary)
    }

    @Test
    fun videoUsesPickedFormat() {
        val post = YouTubePlanner.post(info, "/data/info.json")
        val best = post.resolve(Format.VIDEO, null, "ua").entries.single()
        assertEquals("315+bestaudio[ext=m4a]/315+bestaudio/315", best.ytFormat)
        val p720 = post.firstVideo!!.choices[4]
        val picked = post.resolve(Format.VIDEO, p720, "ua").entries.single()
        assertEquals("136+bestaudio[ext=m4a]/136+bestaudio/136", picked.ytFormat)
        assertEquals("1280×720 H.264", picked.quality)
        // survives the trip to the download job
        val again = DownloadPlan.fromJson(post.resolve(Format.VIDEO, p720, "ua").toJson()).entries.single()
        assertEquals(picked, again)
    }

    @Test
    fun readableErrors() {
        assertTrue(
            YouTubeEngine.friendlyError(
                "WARNING: something\nERROR: [youtube] aqz-KE-bpKQ: Sign in to confirm you’re not a bot. Use --cookies-from-browser"
            ).startsWith("YouTube wants to confirm you're not a bot")
        )
        assertEquals("This video is private.", YouTubeEngine.friendlyError("ERROR: [youtube] aqz-KE-bpKQ: Private video. Sign in"))
        assertEquals("Something else", YouTubeEngine.friendlyError("ERROR: [youtube] aqz-KE-bpKQ: Something else"))
    }
}
