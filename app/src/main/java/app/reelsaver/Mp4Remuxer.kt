package app.reelsaver

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.WritableByteChannel

/**
 * Joins Instagram's DASH files (fragmented MP4: one video-only, one audio-only) into one
 * normal MP4 with its index (moov) at the front.
 *
 * The compressed samples are copied byte for byte, so nothing is re-encoded and any codec
 * works: H.264, HEVC, VP9, AV1, AAC. Android's MediaMuxer can't write VP9 into MP4, and
 * Instagram serves many reels' best quality as VP9 (seen 2026-11-26 on DgKnMHZzkDm).
 *
 * Plain JVM code (no android.*), so it is unit-tested in CI against ffmpeg.
 */
object Mp4Remuxer {

    data class Info(
        val width: Int,
        val height: Int,
        val videoCodec: String?,
        val audioCodec: String?,
        val durationSec: Double,
    ) {
        val description: String
            get() = if (videoCodec == null) {
                "${codecName(audioCodec)} audio".trim()
            } else {
                buildString {
                    if (width > 0 && height > 0) append("${width}×${height} ")
                    append(codecName(videoCodec))
                }.trim()
            }
    }

    fun codecName(fourcc: String?): String = when (fourcc) {
        null -> ""
        "avc1", "avc3" -> "H.264"
        "hvc1", "hev1" -> "HEVC"
        "vp09" -> "VP9"
        "av01" -> "AV1"
        "mp4a" -> "AAC"
        "Opus" -> "Opus"
        else -> fourcc
    }

    private const val MOVIE_TIMESCALE = 1000L
    private const val U32_MAX = 0xFFFFFFFFL

    /**
     * Joins the tracks of [inputs] (fragmented DASH files or normal MP4s) into [out]:
     * the first video track and the first audio track. With [audioOnly], just the audio
     * track, written as an M4A file (the sound exactly as it was, no conversion).
     */
    fun remux(inputs: List<File>, out: File, audioOnly: Boolean = false): Info {
        require(inputs.isNotEmpty()) { "No input files" }
        val all = inputs.flatMap { readTracks(it) }
        val video = if (audioOnly) null else all.firstOrNull { it.handler == "vide" }
        val audio = all.firstOrNull { it.handler == "soun" }
        if (!audioOnly && video == null) throw IOException("No video track in the downloaded files")
        if (audioOnly && audio == null) throw IOException("This video has no sound")
        val tracks = listOfNotNull(video, audio)
        tracks.forEach { if (it.samples.count == 0) throw IOException("${it.file.name}: track has no samples") }

        val durationMs = write(tracks, out)
        return Info(
            width = video?.let { (it.width shr 16).toInt() } ?: 0,
            height = video?.let { (it.height shr 16).toInt() } ?: 0,
            videoCodec = video?.sampleEntry,
            audioCodec = audio?.sampleEntry,
            durationSec = durationMs / 1000.0,
        )
    }

    /** Reads resolution and codecs of any MP4 (fragmented or not). Null if it can't be read. */
    fun probe(file: File): Info? {
        try {
            RandomAccessFile(file, "r").use { raf ->
                val moovBox = topLevel(raf).firstOrNull { it.type == "moov" } ?: return null
                val m = raf.readBox(moovBox)
                val moov = m.boxes(0, m.size).first()
                val traks = m.boxes(moov.body, moov.end).filter { it.type == "trak" }.map { parseTrak(m, it, file, withSamples = false) }
                val video = traks.firstOrNull { it.handler == "vide" } ?: return null
                var seconds = 0.0
                val mvhd = m.child(moov, "mvhd")
                if (mvhd != null) {
                    val v1 = m.u8(mvhd.body) == 1
                    val ts = if (v1) m.u32(mvhd.body + 20) else m.u32(mvhd.body + 12)
                    val dur = if (v1) m.u64(mvhd.body + 24) else m.u32(mvhd.body + 16)
                    if (ts > 0) seconds = dur.toDouble() / ts
                }
                return Info(
                    (video.width shr 16).toInt(), (video.height shr 16).toInt(),
                    video.sampleEntry, traks.firstOrNull { it.handler == "soun" }?.sampleEntry, seconds,
                )
            }
        } catch (e: Exception) {
            return null
        }
    }

    // ---------------------------------------------------------------- reading

    private class SampleTable {
        var count = 0
        var offsets = LongArray(256)
        var sizes = IntArray(256)
        var durations = IntArray(256) // unsigned 32-bit
        var ctos = IntArray(256)
        var sync = BooleanArray(256)

        fun add(offset: Long, size: Int, duration: Int, cto: Int, isSync: Boolean) {
            if (count == sizes.size) {
                val n = count * 2
                offsets = offsets.copyOf(n); sizes = sizes.copyOf(n); durations = durations.copyOf(n)
                ctos = ctos.copyOf(n); sync = sync.copyOf(n)
            }
            offsets[count] = offset; sizes[count] = size; durations[count] = duration
            ctos[count] = cto; sync[count] = isSync
            count++
        }

        fun duration(i: Int): Long = durations[i].toLong() and U32_MAX

        val totalDuration: Long
            get() {
                var sum = 0L
                for (i in 0 until count) sum += duration(i)
                return sum
            }
    }

    private class TrackIn(
        val file: File,
        val trackId: Long,
        val handler: String,
        val timescale: Long,
        val language: Int,
        val matrix: ByteArray,
        val width: Long, // 16.16 fixed point
        val height: Long,
        val hdlr: ByteArray,
        val mediaHeader: ByteArray?,
        val dinf: ByteArray?,
        val stsd: ByteArray,
        val sampleEntry: String,
        val editMediaTime: Long,
        val samples: SampleTable = SampleTable(),
    )

    private class Trex(val duration: Long, val size: Long, val flags: Long)

    /** Samples come from the moov's sample tables (normal MP4) and/or from moof fragments (DASH). */
    private fun readTracks(file: File): List<TrackIn> = RandomAccessFile(file, "r").use { raf ->
        val top = topLevel(raf)
        val moovBox = top.firstOrNull { it.type == "moov" } ?: throw IOException("${file.name}: no moov box")
        val m = raf.readBox(moovBox)
        val moov = m.boxes(0, m.size).first()
        val tracks = m.boxes(moov.body, moov.end).filter { it.type == "trak" }.map { parseTrak(m, it, file) }
        val trex = HashMap<Long, Trex>()
        m.child(moov, "mvex")?.let { mvex ->
            m.boxes(mvex.body, mvex.end).filter { it.type == "trex" }.forEach { t ->
                val p = t.body
                trex[m.u32(p + 4)] = Trex(m.u32(p + 12), m.u32(p + 16), m.u32(p + 20))
            }
        }
        val byId = tracks.associateBy { it.trackId }
        val fileLength = raf.length()
        for (box in top) {
            if (box.type != "moof") continue
            val f = raf.readBox(box)
            parseMoof(f, box.start, byId, trex, fileLength)
        }
        for (t in tracks) {
            val s = t.samples
            for (i in 0 until s.count) {
                if (s.offsets[i] + (s.sizes[i].toLong() and U32_MAX) > fileLength) {
                    throw IOException("${file.name}: sample data past end of file")
                }
            }
        }
        tracks
    }

    private fun parseTrak(m: ByteArray, trak: MBox, file: File, withSamples: Boolean = true): TrackIn {
        val tkhd = m.child(trak, "tkhd") ?: throw IOException("${file.name}: no tkhd")
        val p = tkhd.body
        val tv1 = m.u8(p) == 1
        val trackId = m.u32(p + if (tv1) 20 else 12)
        val d = if (tv1) 12 else 0
        val matrix = m.copyOfRange(p + 40 + d, p + 76 + d)
        val width = m.u32(p + 76 + d)
        val height = m.u32(p + 80 + d)

        val mdia = m.child(trak, "mdia") ?: throw IOException("${file.name}: no mdia")
        val mdhd = m.child(mdia, "mdhd") ?: throw IOException("${file.name}: no mdhd")
        val mv1 = m.u8(mdhd.body) == 1
        val timescale = m.u32(mdhd.body + if (mv1) 20 else 12)
        val language = m.u16(mdhd.body + if (mv1) 32 else 20)
        val hdlr = m.child(mdia, "hdlr") ?: throw IOException("${file.name}: no hdlr")
        val handler = m.type(hdlr.body + 8)
        val minf = m.child(mdia, "minf") ?: throw IOException("${file.name}: no minf")
        val minfKids = m.boxes(minf.body, minf.end)
        val mediaHeader = minfKids.firstOrNull { it.type in setOf("vmhd", "smhd", "nmhd", "sthd", "hmhd") }
        val dinf = minfKids.firstOrNull { it.type == "dinf" }
        val stbl = minfKids.firstOrNull { it.type == "stbl" } ?: throw IOException("${file.name}: no stbl")
        val stsd = m.child(stbl, "stsd") ?: throw IOException("${file.name}: no stsd")

        var editMediaTime = 0L
        m.path(trak, "edts", "elst")?.let { elst ->
            val ev1 = m.u8(elst.body) == 1
            val n = m.u32(elst.body + 4).toInt()
            var o = elst.body + 8
            for (i in 0 until n) {
                val mediaTime = if (ev1) m.u64(o + 8) else m.s32(o + 4).toLong()
                if (mediaTime >= 0) {
                    editMediaTime = mediaTime
                    break
                }
                o += if (ev1) 20 else 12
            }
        }

        val track = TrackIn(
            file = file,
            trackId = trackId,
            handler = handler,
            timescale = if (timescale > 0) timescale else throw IOException("${file.name}: timescale 0"),
            language = language,
            matrix = matrix,
            width = width,
            height = height,
            hdlr = m.copyBox(hdlr),
            mediaHeader = mediaHeader?.let { m.copyBox(it) },
            dinf = dinf?.let { m.copyBox(it) },
            stsd = m.copyBox(stsd),
            sampleEntry = m.type(stsd.body + 12),
            editMediaTime = editMediaTime,
        )
        if (withSamples) readSampleTable(m, stbl, track, file)
        return track
    }

    /** Normal (non-fragmented) MP4: samples listed in stsz/stco/stsc/stts/ctts/stss. */
    private fun readSampleTable(m: ByteArray, stbl: MBox, t: TrackIn, file: File) {
        val stsz = m.child(stbl, "stsz") ?: return
        val count = m.u32(stsz.body + 8).toInt()
        if (count <= 0) return // DASH init segment: samples are in the fragments
        val fixedSize = m.u32(stsz.body + 4)
        if (fixedSize == 0L && stsz.body + 12 + 4L * count > stsz.end) throw IOException("${file.name}: broken stsz")

        val stco = m.child(stbl, "stco")
        val co64 = m.child(stbl, "co64")
        val chunkOffsets: LongArray = when {
            stco != null -> {
                val n = m.u32(stco.body + 4).toInt()
                if (stco.body + 8 + 4L * n > stco.end) throw IOException("${file.name}: broken stco")
                LongArray(n) { m.u32(stco.body + 8 + 4 * it) }
            }
            co64 != null -> {
                val n = m.u32(co64.body + 4).toInt()
                if (co64.body + 8 + 8L * n > co64.end) throw IOException("${file.name}: broken co64")
                LongArray(n) { m.u64(co64.body + 8 + 8 * it) }
            }
            else -> throw IOException("${file.name}: no chunk offsets")
        }

        val stsc = m.child(stbl, "stsc") ?: throw IOException("${file.name}: no stsc")
        val stscCount = m.u32(stsc.body + 4).toInt()
        if (stsc.body + 8 + 12L * stscCount > stsc.end) throw IOException("${file.name}: broken stsc")
        val firstChunks = IntArray(stscCount) { m.u32(stsc.body + 8 + 12 * it).toInt() }
        val perChunk = IntArray(stscCount) { m.u32(stsc.body + 12 + 12 * it).toInt() }

        val durations = expandRuns(m, m.child(stbl, "stts"), count, file)
        val ctts = m.child(stbl, "ctts")
        val ctos = if (ctts != null) expandRuns(m, ctts, count, file) else IntArray(count)
        val stss = m.child(stbl, "stss")
        val sync = if (stss == null) {
            BooleanArray(count) { true }
        } else {
            val n = m.u32(stss.body + 4).toInt()
            if (stss.body + 8 + 4L * n > stss.end) throw IOException("${file.name}: broken stss")
            BooleanArray(count).also { arr ->
                for (k in 0 until n) {
                    val idx = m.u32(stss.body + 8 + 4 * k).toInt() - 1
                    if (idx in 0 until count) arr[idx] = true
                }
            }
        }

        var sample = 0
        var entry = 0
        for (chunk in chunkOffsets.indices) {
            while (entry + 1 < stscCount && firstChunks[entry + 1] <= chunk + 1) entry++
            val n = if (stscCount > 0) perChunk[entry] else 0
            var offset = chunkOffsets[chunk]
            for (k in 0 until n) {
                if (sample >= count) break
                val sz = if (fixedSize != 0L) fixedSize.toInt() else m.s32(stsz.body + 12 + 4 * sample)
                t.samples.add(offset, sz, durations[sample], ctos[sample], sync[sample])
                offset += sz.toLong() and U32_MAX
                sample++
            }
        }
        if (sample != count) throw IOException("${file.name}: sample table lists $count samples, found $sample")
    }

    /** stts / ctts: (count, value) runs -> one value per sample. */
    private fun expandRuns(m: ByteArray, box: MBox?, count: Int, file: File): IntArray {
        val out = IntArray(count)
        if (box == null) return out
        val n = m.u32(box.body + 4).toInt()
        if (box.body + 8 + 8L * n > box.end) throw IOException("${file.name}: broken '${box.type}'")
        var i = 0
        for (k in 0 until n) {
            val runLength = m.u32(box.body + 8 + 8 * k)
            val value = m.s32(box.body + 12 + 8 * k)
            var r = 0L
            while (r < runLength && i < count) {
                out[i++] = value
                r++
            }
        }
        if (i in 1 until count) for (j in i until count) out[j] = out[i - 1]
        return out
    }

    private fun parseMoof(f: ByteArray, moofStart: Long, tracks: Map<Long, TrackIn>, trex: Map<Long, Trex>, fileLength: Long) {
        val moof = f.boxes(0, f.size).first()
        for (traf in f.boxes(moof.body, moof.end)) {
            if (traf.type != "traf") continue
            val tfhd = f.child(traf, "tfhd") ?: throw IOException("traf without tfhd")
            var p = tfhd.body
            val tfFlags = f.u32(p) and 0xFFFFFF
            val track = tracks[f.u32(p + 4)] ?: continue
            val defaults = trex[track.trackId]
            p += 8
            var base = moofStart // default-base-is-moof, or the first traf when no base is given
            if (tfFlags and 0x1L != 0L) { base = f.u64(p); p += 8 }
            if (tfFlags and 0x2L != 0L) p += 4
            var defDuration = defaults?.duration ?: 0L
            var defSize = defaults?.size ?: 0L
            var defFlags = defaults?.flags ?: 0L
            if (tfFlags and 0x8L != 0L) { defDuration = f.u32(p); p += 4 }
            if (tfFlags and 0x10L != 0L) { defSize = f.u32(p); p += 4 }
            if (tfFlags and 0x20L != 0L) { defFlags = f.u32(p); p += 4 }

            var dataPos = base
            for (trun in f.boxes(traf.body, traf.end)) {
                if (trun.type != "trun") continue
                var o = trun.body
                val version = f.u8(o)
                val flags = f.u32(o) and 0xFFFFFF
                val count = f.u32(o + 4)
                o += 8
                if (flags and 0x1L != 0L) { dataPos = base + f.s32(o); o += 4 }
                var firstFlags: Long? = null
                if (flags and 0x4L != 0L) { firstFlags = f.u32(o); o += 4 }
                val perSample = listOf(0x100L, 0x200L, 0x400L, 0x800L).count { flags and it != 0L } * 4
                if (o + count * perSample > trun.end) throw IOException("trun is shorter than its sample count")
                for (i in 0 until count.toInt()) {
                    val duration = if (flags and 0x100L != 0L) f.u32(o).also { o += 4 } else defDuration
                    val size = if (flags and 0x200L != 0L) f.u32(o).also { o += 4 } else defSize
                    val sFlags = when {
                        flags and 0x400L != 0L -> f.u32(o).also { o += 4 }
                        i == 0 && firstFlags != null -> firstFlags
                        else -> defFlags
                    }
                    val cto = if (flags and 0x800L != 0L) {
                        (if (version == 1) f.s32(o) else f.u32(o).toInt()).also { o += 4 }
                    } else 0
                    if (dataPos + size > fileLength) throw IOException("${track.file.name}: sample data past end of file")
                    val isSync = sFlags and 0x10000L == 0L // sample_is_non_sync_sample bit
                    track.samples.add(dataPos, size.toInt(), duration.toInt(), cto, isSync)
                    dataPos += size
                }
            }
        }
    }

    // ---------------------------------------------------------------- writing

    private class Chunk(val track: Int, val first: Int, val count: Int, val startSec: Double, val bytes: Long)

    /** Writes [tracks] to [out]; returns the movie duration in ms. */
    private fun write(tracks: List<TrackIn>, out: File): Long {
        val chunks = planChunks(tracks)
        val payload = chunks.sumOf { it.bytes }
        val ftyp = ftyp(tracks)
        val mdatHeader = if (payload + 8 > U32_MAX) 16 else 8
        val offsets = LongArray(chunks.size)

        var useCo64 = false
        val sizeProbe = buildMoov(tracks, chunks, offsets, useCo64)
        if (ftyp.size + sizeProbe.size + mdatHeader + payload > U32_MAX) useCo64 = true

        val moovSize = buildMoov(tracks, chunks, offsets, useCo64).size
        var pos = ftyp.size.toLong() + moovSize + mdatHeader
        for (i in chunks.indices) { offsets[i] = pos; pos += chunks[i].bytes }
        val moov = buildMoov(tracks, chunks, offsets, useCo64)
        check(moov.size == moovSize) { "moov size changed" }

        val sources = HashMap<File, RandomAccessFile>()
        try {
            FileOutputStream(out).use { fos ->
                fos.write(ftyp)
                fos.write(moov)
                DataOutputStream(fos).apply {
                    if (mdatHeader == 16) { writeInt(1); writeBytes("mdat"); writeLong(payload + 16) }
                    else { writeInt((payload + 8).toInt()); writeBytes("mdat") }
                    flush()
                }
                val dst = fos.channel
                for (c in chunks) {
                    val t = tracks[c.track]
                    val src = sources.getOrPut(t.file) { RandomAccessFile(t.file, "r") }.channel
                    var runStart = -1L
                    var runLen = 0L
                    for (i in c.first until c.first + c.count) {
                        val off = t.samples.offsets[i]
                        val len = t.samples.sizes[i].toLong() and U32_MAX
                        if (runStart >= 0 && runStart + runLen == off) {
                            runLen += len
                        } else {
                            if (runStart >= 0) transfer(src, runStart, runLen, dst)
                            runStart = off
                            runLen = len
                        }
                    }
                    if (runStart >= 0) transfer(src, runStart, runLen, dst)
                }
            }
        } finally {
            sources.values.forEach { runCatching { it.close() } }
        }
        if (out.length() != pos) throw IOException("Output size ${out.length()} != expected $pos")
        return tracks.maxOf { movieDuration(it) }
    }

    private fun transfer(src: FileChannel, start: Long, len: Long, dst: WritableByteChannel) {
        var done = 0L
        while (done < len) {
            val n = src.transferTo(start + done, len - done, dst)
            if (n <= 0) throw IOException("Copy stopped at ${start + done}")
            done += n
        }
    }

    /** ~1 s chunks per track, interleaved by start time so players read audio and video together. */
    private fun planChunks(tracks: List<TrackIn>): List<Chunk> {
        val chunks = ArrayList<Chunk>()
        tracks.forEachIndexed { ti, t ->
            val s = t.samples
            var i = 0
            var time = 0L
            while (i < s.count) {
                val first = i
                val startTime = time
                var dur = 0L
                var bytes = 0L
                while (i < s.count && (i == first || dur < t.timescale)) {
                    dur += s.duration(i)
                    bytes += s.sizes[i].toLong() and U32_MAX
                    time += s.duration(i)
                    i++
                }
                chunks += Chunk(ti, first, i - first, startTime.toDouble() / t.timescale, bytes)
            }
        }
        return chunks.sortedWith(compareBy({ it.startSec }, { it.track }))
    }

    private fun presentationDuration(t: TrackIn): Long = (t.samples.totalDuration - t.editMediaTime).coerceAtLeast(0)

    private fun movieDuration(t: TrackIn): Long = presentationDuration(t) * MOVIE_TIMESCALE / t.timescale

    private fun ftyp(tracks: List<TrackIn>): ByteArray = box("ftyp") {
        if (tracks.none { it.handler == "vide" }) {
            // Audio only: an .m4a file
            writeBytes("M4A ")
            writeInt(0)
            writeBytes("M4A ")
            writeBytes("isom")
            writeBytes("mp42")
            return@box
        }
        writeBytes("isom")
        writeInt(512)
        writeBytes("isom")
        writeBytes("iso2")
        if (tracks.any { it.sampleEntry == "avc1" }) writeBytes("avc1")
        writeBytes("mp41")
    }

    private fun buildMoov(tracks: List<TrackIn>, chunks: List<Chunk>, offsets: LongArray, co64: Boolean): ByteArray {
        val movieDur = tracks.maxOf { movieDuration(it) }
        return box("moov") {
            write(box("mvhd") {
                val v1 = movieDur > U32_MAX
                writeInt(if (v1) 1 shl 24 else 0)
                if (v1) { writeLong(0); writeLong(0); writeInt(MOVIE_TIMESCALE.toInt()); writeLong(movieDur) }
                else { writeInt(0); writeInt(0); writeInt(MOVIE_TIMESCALE.toInt()); writeInt(movieDur.toInt()) }
                writeInt(0x00010000) // rate 1.0
                writeShort(0x0100) // volume 1.0
                writeShort(0); writeInt(0); writeInt(0)
                writeIdentityMatrix()
                repeat(6) { writeInt(0) }
                writeInt(tracks.size + 1) // next_track_ID
            })
            tracks.forEachIndexed { ti, t ->
                val trackChunks = chunks.withIndex().filter { it.value.track == ti }
                write(trak(t, ti + 1, trackChunks.map { it.value }, trackChunks.map { offsets[it.index] }, co64))
            }
        }
    }

    private fun trak(t: TrackIn, id: Int, chunks: List<Chunk>, chunkOffsets: List<Long>, co64: Boolean): ByteArray {
        val s = t.samples
        val mediaDur = s.totalDuration
        val presDur = movieDuration(t)
        val audio = t.handler == "soun"
        return box("trak") {
            write(box("tkhd") {
                val v1 = presDur > U32_MAX
                writeInt((if (v1) 1 shl 24 else 0) or 0x3) // enabled, in movie
                if (v1) { writeLong(0); writeLong(0); writeInt(id); writeInt(0); writeLong(presDur) }
                else { writeInt(0); writeInt(0); writeInt(id); writeInt(0); writeInt(presDur.toInt()) }
                writeLong(0) // reserved
                writeShort(0) // layer
                writeShort(0) // alternate group
                writeShort(if (audio) 0x0100 else 0)
                writeShort(0)
                write(t.matrix)
                writeInt(t.width.toInt())
                writeInt(t.height.toInt())
            })
            if (t.editMediaTime > 0) {
                write(box("edts") {
                    write(box("elst") {
                        val v1 = presDur > U32_MAX || t.editMediaTime > Int.MAX_VALUE
                        writeInt(if (v1) 1 shl 24 else 0)
                        writeInt(1)
                        if (v1) { writeLong(presDur); writeLong(t.editMediaTime) }
                        else { writeInt(presDur.toInt()); writeInt(t.editMediaTime.toInt()) }
                        writeShort(1); writeShort(0) // rate 1.0
                    })
                })
            }
            write(box("mdia") {
                write(box("mdhd") {
                    val v1 = mediaDur > U32_MAX
                    writeInt(if (v1) 1 shl 24 else 0)
                    if (v1) { writeLong(0); writeLong(0); writeInt(t.timescale.toInt()); writeLong(mediaDur) }
                    else { writeInt(0); writeInt(0); writeInt(t.timescale.toInt()); writeInt(mediaDur.toInt()) }
                    writeShort(t.language)
                    writeShort(0)
                })
                write(t.hdlr)
                write(box("minf") {
                    write(t.mediaHeader ?: if (audio) {
                        box("smhd") { writeInt(0); writeInt(0) }
                    } else {
                        box("vmhd") { writeInt(1); writeLong(0) }
                    })
                    write(t.dinf ?: box("dinf") {
                        write(box("dref") { writeInt(0); writeInt(1); write(box("url ") { writeInt(1) }) })
                    })
                    write(stbl(t, chunks, chunkOffsets, co64))
                })
            })
        }
    }

    private fun stbl(t: TrackIn, chunks: List<Chunk>, chunkOffsets: List<Long>, co64: Boolean): ByteArray {
        val s = t.samples
        return box("stbl") {
            write(t.stsd)
            write(box("stts") {
                writeInt(0)
                val rle = runs(s.count) { s.durations[it] }
                writeInt(rle.size)
                rle.forEach { (count, value) -> writeInt(count); writeInt(value) }
            })
            if ((0 until s.count).any { s.ctos[it] != 0 }) {
                write(box("ctts") {
                    val negative = (0 until s.count).any { s.ctos[it] < 0 }
                    writeInt(if (negative) 1 shl 24 else 0)
                    val rle = runs(s.count) { s.ctos[it] }
                    writeInt(rle.size)
                    rle.forEach { (count, value) -> writeInt(count); writeInt(value) }
                })
            }
            if ((0 until s.count).any { !s.sync[it] }) {
                write(box("stss") {
                    writeInt(0)
                    val syncs = (0 until s.count).filter { s.sync[it] }
                    writeInt(syncs.size)
                    syncs.forEach { writeInt(it + 1) }
                })
            }
            write(box("stsc") {
                writeInt(0)
                val entries = ArrayList<IntArray>()
                chunks.forEachIndexed { i, c ->
                    if (entries.isEmpty() || entries.last()[1] != c.count) entries += intArrayOf(i + 1, c.count)
                }
                writeInt(entries.size)
                entries.forEach { writeInt(it[0]); writeInt(it[1]); writeInt(1) }
            })
            write(box("stsz") {
                writeInt(0)
                val allSame = (1 until s.count).all { s.sizes[it] == s.sizes[0] }
                if (allSame) { writeInt(s.sizes[0]); writeInt(s.count) }
                else { writeInt(0); writeInt(s.count); for (i in 0 until s.count) writeInt(s.sizes[i]) }
            })
            if (co64) {
                write(box("co64") { writeInt(0); writeInt(chunkOffsets.size); chunkOffsets.forEach { writeLong(it) } })
            } else {
                write(box("stco") { writeInt(0); writeInt(chunkOffsets.size); chunkOffsets.forEach { writeInt(it.toInt()) } })
            }
        }
    }

    /** Run-length encodes values[0 until n] as (count, value) pairs. */
    private inline fun runs(n: Int, value: (Int) -> Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < n) {
            val v = value(i)
            var j = i + 1
            while (j < n && value(j) == v) j++
            out += (j - i) to v
            i = j
        }
        return out
    }

    // ---------------------------------------------------------------- box helpers

    private fun box(type: String, content: DataOutputStream.() -> Unit): ByteArray {
        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        out.writeInt(0)
        out.writeBytes(type)
        out.content()
        out.flush()
        val bytes = bos.toByteArray()
        val size = bytes.size
        bytes[0] = (size ushr 24).toByte()
        bytes[1] = (size ushr 16).toByte()
        bytes[2] = (size ushr 8).toByte()
        bytes[3] = size.toByte()
        return bytes
    }

    private fun DataOutputStream.writeIdentityMatrix() {
        writeInt(0x00010000); writeInt(0); writeInt(0)
        writeInt(0); writeInt(0x00010000); writeInt(0)
        writeInt(0); writeInt(0); writeInt(0x40000000)
    }

    private class FBox(val type: String, val start: Long, val size: Long)

    private class MBox(val type: String, val start: Int, val header: Int, val end: Int) {
        val body: Int get() = start + header
    }

    private fun topLevel(raf: RandomAccessFile): List<FBox> {
        val len = raf.length()
        val list = ArrayList<FBox>()
        val hdr = ByteArray(16)
        var pos = 0L
        while (pos + 8 <= len) {
            raf.seek(pos)
            raf.readFully(hdr, 0, 8)
            var size = hdr.u32(0)
            val type = hdr.type(4)
            if (size == 1L) {
                raf.readFully(hdr, 8, 8)
                size = hdr.u64(8)
            } else if (size == 0L) {
                size = len - pos
            }
            if (size < 8 || pos + size > len) throw IOException("The file is incomplete or damaged (box '$type' at $pos)")
            list += FBox(type, pos, size)
            pos += size
        }
        return list
    }

    private fun RandomAccessFile.readBox(box: FBox): ByteArray {
        if (box.size > 64L * 1024 * 1024) throw IOException("'${box.type}' box is too big to read")
        val bytes = ByteArray(box.size.toInt())
        seek(box.start)
        readFully(bytes)
        return bytes
    }

    private fun ByteArray.boxes(from: Int, to: Int): List<MBox> {
        val list = ArrayList<MBox>()
        var i = from
        while (i + 8 <= to) {
            var size = u32(i)
            var header = 8
            if (size == 1L) { size = u64(i + 8); header = 16 }
            else if (size == 0L) size = (to - i).toLong()
            if (size < header || i + size > to) throw IOException("Damaged MP4 box '${type(i + 4)}'")
            list += MBox(type(i + 4), i, header, (i + size).toInt())
            i += size.toInt()
        }
        return list
    }

    private fun ByteArray.child(box: MBox, type: String): MBox? = boxes(box.body, box.end).firstOrNull { it.type == type }

    private fun ByteArray.path(box: MBox, vararg types: String): MBox? {
        var current = box
        for (t in types) current = child(current, t) ?: return null
        return current
    }

    private fun ByteArray.copyBox(box: MBox): ByteArray = copyOfRange(box.start, box.end)
    private fun ByteArray.u8(o: Int): Int = this[o].toInt() and 0xFF
    private fun ByteArray.u16(o: Int): Int = (u8(o) shl 8) or u8(o + 1)
    private fun ByteArray.u32(o: Int): Long =
        (u8(o).toLong() shl 24) or (u8(o + 1).toLong() shl 16) or (u8(o + 2).toLong() shl 8) or u8(o + 3).toLong()
    private fun ByteArray.s32(o: Int): Int = u32(o).toInt()
    private fun ByteArray.u64(o: Int): Long = (u32(o) shl 32) or u32(o + 4)
    private fun ByteArray.type(o: Int): String = String(this, o, 4, Charsets.ISO_8859_1)
}
