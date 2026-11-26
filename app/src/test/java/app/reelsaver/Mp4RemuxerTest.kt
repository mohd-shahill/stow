package app.reelsaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs Mp4Remuxer on every case folder in $REMUX_CASES (each holds video.mp4 and maybe audio.mp4)
 * and writes out.mp4 next to them. CI then checks each out.mp4 with ffprobe/ffmpeg
 * (tools/check-remux-output.sh). Skipped when REMUX_CASES isn't set.
 */
class Mp4RemuxerTest {

    @Test
    fun remuxCases() {
        val root = System.getenv("REMUX_CASES")?.let(::File)
        assumeTrue("REMUX_CASES not set", root != null && root.isDirectory)
        val cases = root!!.listFiles { f -> f.isDirectory }!!.sortedBy { it.name }
        assertTrue("no test cases in $root", cases.isNotEmpty())

        for (case in cases) {
            val video = File(case, "video.mp4")
            val audio = File(case, "audio.mp4")
            val out = File(case, "out.mp4")
            val inputs = listOfNotNull(video.takeIf { it.exists() }, audio.takeIf { it.exists() })
            val info = Mp4Remuxer.remux(inputs, out)
            println("${case.name}: $info -> ${out.length()} bytes")
            assertTrue("${case.name}: empty output", out.length() > 0)
            assertTrue("${case.name}: no size", info.width > 0 && info.height > 0)
            assertEquals("${case.name}: audio missing", audio.exists(), info.audioCodec != null)
            assertEquals("${case.name}: probe disagrees", info.description, Mp4Remuxer.probe(out)?.description)
        }
    }
}
