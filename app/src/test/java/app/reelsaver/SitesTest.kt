package app.reelsaver

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * resources/sites/SITE.json are yt-dlp 2026.12.12's real answers (2026-12-15) with names and links removed;
 * resources/youtube/info.json is shaped like its answer for a YouTube video.
 */
class SitesTest {

    private fun json(path: String) = JSONObject(javaClass.getResource(path)!!.readText())

    private fun post(site: String, canDecode: (String) -> Boolean = { true }) =
        InfoPlanner.post(listOf(json("/sites/$site.json") to "/data/$site.json"), canDecode = canDecode)

    private fun choices(site: String) = post(site).items.single().choices

    // ------------------------------------------------------------ links

    @Test
    fun knowsTheSite() {
        assertEquals(Site.TIKTOK, Site.of("https://vm.tiktok.com/ZMabc/"))
        assertEquals(Site.REDDIT, Site.of("https://www.reddit.com/r/videos/comments/abc/title/"))
        assertEquals(Site.REDDIT, Site.of("https://v.redd.it/abc"))
        assertEquals(Site.PINTEREST, Site.of("https://www.pinterest.co.uk/pin/123/"))
        assertEquals(Site.BLUESKY, Site.of("https://bsky.app/profile/a/post/b"))
        assertEquals(Site.OTHER, Site.of("https://notreddit.com/x"))
        assertEquals(Site.OTHER, Site.of("https://example.org/video"))
    }

    @Test
    fun anyLinkWorksAndKnownOnesUseTheirReader() {
        assertTrue(Links.parse("https://www.instagram.com/p/Df5WFYiJXmA/") is PostLink.Instagram)
        assertTrue(Links.parse("https://youtu.be/aqz-KE-bpKQ") is PostLink.YouTube)
        val tiktok = Links.parse("Check out this video! https://vm.tiktok.com/ZMabc/.") as PostLink.Other
        assertEquals("https://vm.tiktok.com/ZMabc/", tiktok.url)
        assertEquals(Site.TIKTOK, tiktok.site)
        assertNull(Links.parse("no link here"))
    }

    @Test
    fun severalLinksAtOnce() {
        val links = Links.parseAll(
            "https://youtu.be/aqz-KE-bpKQ\nhttps://x.com/a/status/123456789 and https://vimeo.com/1\n" +
                "https://www.youtube.com/watch?v=aqz-KE-bpKQ" // the same video again
        )
        assertEquals(listOf(Site.YOUTUBE, Site.X, Site.VIMEO), links.map { it.site })
    }

    @Test
    fun youTubeLinks() {
        val id = "aqz-KE-bpKQ"
        listOf(
            "https://www.youtube.com/watch?v=$id", "https://youtu.be/$id?si=abc123", "https://www.youtube.com/shorts/$id",
            "https://m.youtube.com/watch?v=$id&t=42", "https://music.youtube.com/watch?v=$id&list=RDAMVM",
            "https://www.youtube.com/watch?feature=share&v=$id", "https://www.youtube.com/live/$id?si=x",
        ).forEach { assertEquals(it, id, YouTubeLinks.parse(it)?.videoId) }
        assertNull(YouTubeLinks.parse("https://www.youtube.com/@somechannel"))
    }

    // ------------------------------------------------------------ what each site offers

    @Test
    fun tikTokWithoutTheWatermarkedFile() {
        val c = choices("tiktok").single()
        assertEquals("576p", c.headline)
        assertEquals("h264_540p_800567-1", c.formatSpec) // the highest bitrate, sound included
        assertEquals("576×1024 · H.264", c.detail)
    }

    @Test
    fun facebookJoinsVideoAndSound() {
        val c = choices("facebook")
        assertEquals(listOf("1080p", "720p", "540p", "360p"), c.map { it.headline })
        assertTrue(c[0].formatSpec!!.startsWith("1740195457241843v+bestaudio[ext=m4a]"))
    }

    @Test
    fun bestFileEvenWhenItsCodecIsUnknown() {
        assertEquals("V_720P", choices("pinterest")[0].formatSpec)
        assertEquals("1080p", choices("pinterest")[0].headline)
        assertEquals("blob", choices("bluesky")[0].formatSpec)
        assertEquals("1080p", choices("twitch")[0].headline) // height only, no width
        assertEquals("720p", choices("streamable")[0].headline)
    }

    @Test
    fun noSizesMeansOneOriginal() {
        val c = choices("linkedin").single()
        assertEquals("Original", c.headline)
        assertEquals("2", c.formatSpec)
    }

    @Test
    fun soundOnlySite() {
        val post = post("soundcloud")
        assertEquals(1, post.sounds)
        assertEquals(0, post.videos)
        assertNull(post.firstVideo)
        // Asking for video still saves the song: it's all there is.
        val entry = post.resolve(Format.VIDEO, null, "ua").entries.single()
        assertTrue(entry.audioOnly)
        assertEquals("AAC 96 kbps audio", entry.quality)
    }

    @Test
    fun soundFromAVideoWithoutASeparateTrack() {
        val entry = post("streamable").resolve(Format.AUDIO, null, "ua").entries.single()
        assertTrue(entry.ytFormat!!.endsWith("/best")) // falls back to the file the sound is taken from
    }

    // ------------------------------------------------------------ YouTube

    private val youTube get() = InfoPlanner.post(listOf(json("/youtube/info.json") to "/data/info.json"), Site.YOUTUBE)

    @Test
    fun oneChoicePerResolutionBestFirst() {
        assertEquals("Some Channel", youTube.username)
        val c = youTube.items.single().choices
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "720p", "360p"), c.map { it.headline })
        assertEquals("VP9 60fps", c[0].codec)
        assertEquals("315+bestaudio[ext=m4a]/315+bestaudio/315", c[0].formatSpec)
        assertEquals(18_000_000L + 129_500L, c[0].bitrate) // the sound counts too
        assertEquals("H.264", c[4].codec)
    }

    @Test
    fun skipsCodecsThePhoneCantPlay() {
        val c = InfoPlanner.post(listOf(json("/youtube/info.json") to "x")) { !it.startsWith("vp09") }.items.single().choices
        assertEquals("AV1 60fps", c[0].codec)
        assertEquals("H.264 60fps", c.first { it.headline == "1080p" }.codec)
        assertTrue(c.none { it.headline == "1440p" }) // VP9 only
    }

    @Test
    fun usualQuality() {
        assertNull(youTube.choiceFor(Quality.BEST))
        assertEquals("1080p", youTube.choiceFor(Quality.P1080)!!.headline)
        assertEquals("360p", youTube.choiceFor(Quality.P480)!!.headline) // no 480p: the next one down
        assertTrue(youTube.resolve(Quality.AUDIO, "ua").entries.single().audioOnly)
        assertEquals("360p", post("facebook").choiceFor(Quality.P480)!!.headline)
        // Everything is bigger than the limit: the smallest there is.
        assertEquals(null, post("tiktok").choiceFor(Quality.P480))
    }

    @Test
    fun planSurvivesTheTripToTheDownloadJob() {
        val plan = youTube.copy(title = "A title", sourceUrl = "https://youtu.be/x").resolve(Format.VIDEO, youTube.firstVideo!!.choices[4], "ua")
        assertEquals("136+bestaudio[ext=m4a]/136+bestaudio/136", plan.entries.single().ytFormat)
        assertEquals(plan, DownloadPlan.fromJson(plan.toJson()))
        assertEquals("A title", plan.displayTitle)
    }

    // ------------------------------------------------------------ messages

    @Test
    fun readableErrors() {
        fun explain(line: String, site: Site = Site.REDDIT) = YtDlpErrors.explain("WARNING: x\nERROR: $line", site)
        val reddit = explain("[Reddit] 124pp33: Account authentication is required. Use --cookies-from-browser or --cookies")
        assertTrue(reddit.needsLogin)
        assertEquals("Reddit only shows this post after you log in.", reddit.message)
        assertTrue(explain("[vimeo] 39: The web client only works when logged-in. Use --cookies", Site.VIMEO).needsLogin)
        val bot = explain("[youtube] aqz-KE-bpKQ: Sign in to confirm you’re not a bot. Use --cookies-from-browser", Site.YOUTUBE)
        assertFalse(bot.needsLogin)
        assertTrue(bot.message.contains("not a bot"))
        assertEquals("This video is private.", explain("[youtube] aqz-KE-bpKQ: Private video. Sign in").message)
        assertTrue(explain("Unsupported URL: https://example.org/").message.startsWith("The downloader doesn't know this page"))
        assertTrue(explain("[Snap] 1: Unable to download webpage: HTTP Error 404: Not Found").message.contains("doesn't exist"))
        assertEquals("Something else", explain("[youtube] aqz-KE-bpKQ: Something else").message)
    }

    @Test
    fun captionsBecomeTitles() {
        assertEquals("Look at this", firstLine("\n  Look at this https://t.co/abc\nsecond line"))
        assertNull(firstLine("https://t.co/abc"))
    }
}
