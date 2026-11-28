package app.reelsaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs Mp4Remuxer on every case folder in $REMUX_CASES (video.mp4 and/or audio.mp4; an
 * "audio-only" file means M4A mode) and writes out.mp4 / out.m4a next to them. CI then checks
 * each output with ffprobe/ffmpeg (tools/check-remux-output.sh). Skipped when REMUX_CASES isn't set.
 */
class Mp4RemuxerTest {

    @Test
    fun remuxCases() {
        val root = System.getenv("REMUX_CASES")?.let(::File)
        assumeTrue("REMUX_CASES not set", root != null && root.isDirectory)
        val cases = root!!.listFiles { f -> f.isDirectory }!!.sortedBy { it.name }
        assertTrue("no test cases in $root", cases.isNotEmpty())

        for (case in cases) {
            val audioOnly = File(case, "audio-only").exists()
            val inputs = listOf("video.mp4", "audio.mp4").map { File(case, it) }.filter { it.exists() }
            val out = File(case, if (audioOnly) "out.m4a" else "out.mp4")
            val info = Mp4Remuxer.remux(inputs, out, audioOnly)
            println("${case.name}: $info -> ${out.length()} bytes")
            assertTrue("${case.name}: empty output", out.length() > 0)
            if (audioOnly) {
                assertNull("${case.name}: video in audio-only output", info.videoCodec)
                assertEquals("${case.name}: description", "AAC audio", info.description)
            } else {
                assertTrue("${case.name}: no size", info.width > 0 && info.height > 0)
                assertEquals("${case.name}: probe disagrees", info.description, Mp4Remuxer.probe(out)?.description)
            }
        }
    }
}
