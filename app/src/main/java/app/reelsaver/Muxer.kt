package app.reelsaver

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Joins a video-only file and an audio-only file into one MP4 without re-encoding
 * (muxing), so there is no quality loss. Also turns Instagram's fragmented MP4
 * DASH files into a normal MP4 when there is no audio.
 */
object Muxer {

    fun mux(videoFile: File, audioFile: File?, out: File) {
        val videoEx = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
        val audioEx = audioFile?.let { f -> MediaExtractor().apply { setDataSource(f.absolutePath) } }
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoIndex = findTrack(videoEx, "video/") ?: throw IOException("The downloaded video has no video track")
            videoEx.selectTrack(videoIndex)
            val videoFormat = videoEx.getTrackFormat(videoIndex)
            val outVideo = muxer.addTrack(videoFormat)

            var outAudio = -1
            var audioFormat: MediaFormat? = null
            if (audioEx != null) {
                val audioIndex = findTrack(audioEx, "audio/")
                if (audioIndex != null) {
                    audioEx.selectTrack(audioIndex)
                    audioFormat = audioEx.getTrackFormat(audioIndex)
                    outAudio = muxer.addTrack(audioFormat)
                }
            }
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }

            val bufferSize = maxOf(maxInput(videoFormat), audioFormat?.let { maxInput(it) } ?: 0, 4 * 1024 * 1024)
            val buffer = ByteBuffer.allocateDirect(bufferSize)
            val info = MediaCodec.BufferInfo()

            muxer.start()
            var videoDone = false
            var audioDone = outAudio < 0
            // Interleave by timestamp so players can stream the file smoothly.
            while (!videoDone || !audioDone) {
                val useVideo = when {
                    audioDone -> true
                    videoDone -> false
                    else -> videoEx.sampleTime <= audioEx!!.sampleTime
                }
                val ex = if (useVideo) videoEx else audioEx!!
                val track = if (useVideo) outVideo else outAudio
                buffer.clear()
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) {
                    if (useVideo) videoDone = true else audioDone = true
                    continue
                }
                val keyFrame = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, ex.sampleTime, if (keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(track, buffer, info)
                ex.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            videoEx.release()
            audioEx?.release()
        }
    }

    private fun findTrack(ex: MediaExtractor, prefix: String): Int? =
        (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        }

    private fun maxInput(format: MediaFormat): Int =
        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
}
