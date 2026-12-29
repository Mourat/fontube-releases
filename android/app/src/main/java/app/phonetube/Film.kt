package app.phonetube

import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Joins a picture and its sounds into one mp4 (ISO/IEC 14496-12). MediaMuxer does it too, but one frame after another: an hour of
 * video took a minute, and the player stood still. Here the frames are copied in large pieces, only the tables are new.
 * Reads what a download brings (fragments, "moof") and what MediaMuxer writes for a sound (tables, "stbl"), each with one track.
 */
object Film {
    /** Of the times that belong to the whole film */
    private const val SCALE = 1000L

    /** @param tracks the picture and then the sounds. Only the first sound is on: some players play all that are, at once */
    fun join(tracks: List<File>, russian: File?, into: File, signal: CancellationSignal?) {
        val sources = mutableListOf<Source>()
        try {
            tracks.forEach { sources += Source(it) }
            // In the order of time, as a player reads them
            val pieces = sources.flatMap { it.pieces }.sortedBy { it.start }
            var size = 0L
            pieces.forEach { it.place = size; size += it.size }

            FileOutputStream(into).channel.use { out ->
                val type = bytes { box("ftyp") { writeBytes("isom"); writeInt(0x200); writeBytes("isomiso2mp41mp42") } }
                val head = { begin: Long -> bytes { movie(sources, tracks.indexOf(russian), begin) } }
                // The places of the frames depend on the size of the tables, the size not on the places
                val begin = type.size + head(0).size + 16L
                out.writeAll(type + head(begin) + bytes { writeInt(1); writeBytes("mdat"); writeLong(size + 16) })
                for (piece in pieces) {
                    signal?.throwIfCanceled()
                    var done = 0L
                    while (done < piece.size) {
                        val count = piece.file.transferTo(piece.offset + done, piece.size - done, out)
                        check(count > 0) { "The file ends too early" }
                        done += count
                    }
                }
            }
        } finally {
            sources.forEach(Closeable::close)
        }
    }

    private fun DataOutputStream.movie(sources: List<Source>, russian: Int, begin: Long) = box("moov") {
        box("mvhd") {
            writeInt(0); writeLong(0); writeInt(SCALE.toInt()); writeInt(sources.maxOf { it.milliseconds }.toInt())
            writeInt(0x10000); writeShort(0x100); write(ByteArray(10))
            for (value in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(value)
            write(ByteArray(24)); writeInt(sources.size + 1)
        }
        sources.forEachIndexed { i, source -> track(source, i, i == russian, begin) }
    }

    private fun DataOutputStream.track(source: Source, i: Int, isRussian: Boolean, begin: Long) = box("trak") {
        val isSound = i > 0
        box("tkhd") {
            // 1: on, 2: part of the film
            writeInt(if (i > 1) 2 else 3); writeLong(0); writeInt(i + 1); writeInt(0); writeInt(source.milliseconds.toInt()); writeLong(0)
            // The end is the same in both versions: layer, group, volume, matrix, width, height. Of a group one track is played
            val end = source.trackHead.tail(52)
            if (isSound) { end[2] = 0; end[3] = 1 }
            write(end)
        }
        if (source.skipped > 0) box("edts") {
            box("elst") { writeInt(0); writeInt(1); writeInt(source.milliseconds.toInt()); writeInt(source.skipped); writeInt(0x10000) }
        }
        box("mdia") {
            box("mdhd") {
                writeInt(0); writeLong(0); writeInt(source.scale); writeInt(source.length.toInt())
                // Three letters of 5 bits
                if (isRussian) writeInt("rus".fold(0) { all, letter -> all shl 5 or (letter - '`') } shl 16) else write(source.mediaHead.tail(4))
            }
            write(source.handler.all())
            box("minf") {
                source.information.filter { it.name != "stbl" }.forEach { write(it.all()) }
                box("stbl") { tables(source, begin) }
            }
        }
    }

    private fun DataOutputStream.tables(source: Source, begin: Long) {
        write(source.description.all())
        box("stts") { writeInt(0); runs(source.durations) }
        if (source.shifts.any { it != 0 }) box("ctts") {
            writeInt(if (source.shifts.any { it < 0 }) 1 shl 24 else 0); runs(source.shifts)
        }
        val keys = source.keys.indices().filter { source.keys[it] == 1 }
        if (keys.size < source.keys.size) box("stss") { writeInt(0); writeInt(keys.size); keys.forEach { writeInt(it + 1) } }
        box("stsz") { writeInt(0); writeInt(0); writeInt(source.sizes.size); source.sizes.indices().forEach { writeInt(source.sizes[it]) } }
        box("stsc") {
            val changes = source.pieces.indices.filter { it == 0 || source.pieces[it].count != source.pieces[it - 1].count }
            writeInt(0); writeInt(changes.size)
            changes.forEach { writeInt(it + 1); writeInt(source.pieces[it].count); writeInt(1) }
        }
        box("co64") { writeInt(0); writeInt(source.pieces.size); source.pieces.forEach { writeLong(begin + it.place) } }
    }

    /** Equal values that follow each other: their count and the value */
    private fun DataOutputStream.runs(values: Numbers) {
        val starts = values.indices().filter { it == 0 || values[it] != values[it - 1] }
        writeInt(starts.size)
        starts.forEachIndexed { i, start -> writeInt((starts.getOrNull(i + 1) ?: values.size) - start); writeInt(values[start]) }
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

    private fun DataOutputStream.box(name: String, body: DataOutputStream.() -> Unit) {
        val content = bytes(body)
        writeInt(content.size + 8); writeBytes(name); write(content)
    }

    private fun FileChannel.writeAll(data: ByteArray) = ByteBuffer.wrap(data).let { while (it.hasRemaining()) write(it) }

    /** Frames that lie together in a file. @property start in seconds @property place in the new file, from the begin of the frames */
    private class Piece(val file: FileChannel, val offset: Long, val size: Long, val start: Double, val count: Int, var place: Long = 0)

    /** A list without an object for each of some hundred thousand frames */
    private class Numbers {
        private var values = IntArray(4096)
        var size = 0
            private set
        operator fun get(i: Int) = values[i]
        operator fun set(i: Int, value: Int) { values[i] = value }
        fun add(value: Int) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }
        fun indices() = 0 until size
        fun any(test: (Int) -> Boolean) = indices().any { test(values[it]) }
    }

    /** @property body without the size and the name */
    private class Box(val name: String, private val whole: ByteBuffer, head: Int) {
        val body: ByteBuffer = whole.part(head, whole.limit() - head)
        fun all() = ByteArray(whole.limit()).also { whole.duplicate().get(it) }
        fun tail(count: Int) = all().run { copyOfRange(size - count, size) }
        fun boxes(): List<Box> = body.boxes()
        operator fun get(name: String) = find(name) ?: error("No $name in ${this.name}")
        fun find(name: String) = boxes().find { it.name == name }
    }

    // As a Buffer: the methods of ByteBuffer itself came with Android 9
    private fun ByteBuffer.part(from: Int, size: Int): ByteBuffer = duplicate().also { (it as Buffer).limit(from + size); (it as Buffer).position(from) }.slice()

    private fun ByteBuffer.boxes(): List<Box> {
        val found = mutableListOf<Box>()
        var at = 0
        while (at + 8 <= limit()) {
            val size = getInt(at)
            check(size >= 8 && size <= limit() - at) { "Not a box" }
            found += Box(ByteArray(4) { get(at + 4 + it) }.decodeToString(), part(at, size), 8)
            at += size
        }
        return found
    }

    private fun ByteBuffer.unsigned(at: Int) = getInt(at).toLong() and 0xffffffffL

    /** A file with one track */
    private class Source(file: File) : Closeable {
        private val channel = FileInputStream(file).channel
        private val movie: Box
        private val media: Box
        val trackHead: Box
        val mediaHead: Box
        val handler: Box
        val information: List<Box>
        val description: Box
        val scale: Int
        /** How much of the begin is not played */
        val skipped: Int
        val durations = Numbers()
        val sizes = Numbers()
        /** From the time of decoding to the time on the screen */
        val shifts = Numbers()
        val keys = Numbers()
        val pieces = mutableListOf<Piece>()
        var length = 0L
            private set
        val milliseconds get() = length * SCALE / scale

        init {
            try {
                var found: Box? = null
                val fragments = mutableListOf<Pair<Long, Box>>()
                var at = 0L
                while (at + 8 <= channel.size()) {
                    val head = read(at, minOf(16, channel.size() - at).toInt())
                    val size = when (val short = head.unsigned(0)) { 0L -> channel.size() - at; 1L -> head.getLong(8); else -> short }
                    check(size >= 8 && at + size <= channel.size()) { "Not a whole mp4" }
                    when (ByteArray(4) { head.get(4 + it) }.decodeToString()) {
                        "moov" -> found = Box("moov", read(at, size.toInt()), 8)
                        "moof" -> fragments += at to Box("moof", read(at, size.toInt()), 8)
                    }
                    at += size
                }
                movie = found ?: error("No moov")
                val track = movie["trak"]
                trackHead = track["tkhd"]
                media = track["mdia"]
                mediaHead = media["mdhd"]
                handler = media["hdlr"]
                information = media["minf"].boxes()
                val tables = media["minf"]["stbl"]
                description = tables["stsd"]
                scale = mediaHead.body.run { getInt(if (get(0) == 1.toByte()) 20 else 12) }
                skipped = track.find("edts")?.find("elst")?.body?.run {
                    val isLong = get(0) == 1.toByte()
                    val times = List(getInt(4)) { if (isLong) getLong(8 + it * 20 + 8).toInt() else getInt(8 + it * 12 + 4) }
                    times.find { it >= 0 }
                } ?: 0
                if (fragments.isEmpty()) readTables(tables) else fragments.forEach { (offset, fragment) -> readFragment(offset, fragment) }
                check(pieces.isNotEmpty()) { "No frames" }
            } catch (error: Exception) {
                close()
                throw error
            }
        }

        private fun read(from: Long, size: Int): ByteBuffer {
            val data = ByteBuffer.allocate(size)
            while (data.hasRemaining()) check(channel.read(data, from + data.position()) > 0) { "The file ends too early" }
            return data.part(0, size)
        }

        private fun add(duration: Int, size: Int, shift: Int, isKey: Boolean) {
            durations.add(duration); sizes.add(size); shifts.add(shift); keys.add(if (isKey) 1 else 0)
            length += duration
        }

        private fun readFragment(offset: Long, fragment: Box) {
            // The usual duration, size and flags
            val usual = movie["mvex"]["trex"].body.run { IntArray(3) { getInt(12 + it * 4) } }
            for (part in fragment.boxes().filter { it.name == "traf" }) {
                val head = part["tfhd"].body
                val given = head.getInt(0)
                var at = 8
                val base = if (given and 1 != 0) head.getLong(at).also { at += 8 } else offset
                if (given and 2 != 0) at += 4
                for (i in 0..2) if (given and (8 shl i) != 0) { usual[i] = head.getInt(at); at += 4 }

                part.find("tfdt")?.body?.run {
                    // A hole in the times makes the frame before it longer
                    val hole = (if (get(0) == 1.toByte()) getLong(4) else unsigned(4)) - length
                    if (hole > 0 && durations.size > 0) { durations[durations.size - 1] += hole.toInt(); length += hole }
                }
                var place = base
                for (run in part.boxes().filter { it.name == "trun" }.map { it.body }) {
                    val has = run.getInt(0)
                    val count = run.getInt(4)
                    var next = 8
                    val read = { run.getInt(next).also { next += 4 } }
                    if (has and 1 != 0) place = base + read()
                    val first = if (has and 4 != 0) read() else null
                    val start = length.toDouble() / scale
                    var total = 0L
                    for (i in 0 until count) {
                        val duration = if (has and 0x100 != 0) read() else usual[0]
                        val size = if (has and 0x200 != 0) read() else usual[1]
                        val flags = if (has and 0x400 != 0) read() else first?.takeIf { i == 0 } ?: usual[2]
                        // 0x10000: needs other frames
                        add(duration, size, if (has and 0x800 != 0) read() else 0, flags and 0x10000 == 0)
                        total += size
                    }
                    if (count > 0) pieces += Piece(channel, place, total, start, count)
                    place += total
                }
            }
        }

        /** Of a sound: every frame stands for itself and in its order */
        private fun readTables(tables: Box) {
            check(tables.find("ctts") == null && tables.find("stss") == null) { "Not a sound" }
            val times = tables["stts"].body.run { (0 until getInt(4)).asSequence().flatMap { i -> List(getInt(8 + i * 8)) { getInt(12 + i * 8) } } }.iterator()
            val lengths = tables["stsz"].body
            val same = lengths.getInt(4)
            val runs = tables["stsc"].body
            val places = tables.find("co64")?.body ?: tables["stco"].body
            val isLong = tables.find("co64") != null
            var run = 0
            var frame = 0
            for (i in 0 until places.getInt(4)) {
                if (run + 1 < runs.getInt(4) && runs.getInt(8 + (run + 1) * 12) <= i + 1) run++
                val count = runs.getInt(12 + run * 12)
                val start = length.toDouble() / scale
                var total = 0L
                repeat(count) {
                    val size = if (same != 0) same else lengths.getInt(12 + frame * 4)
                    add(times.next(), size, 0, true)
                    total += size
                    frame++
                }
                pieces += Piece(channel, if (isLong) places.getLong(8 + i * 8) else places.unsigned(8 + i * 4), total, start, count)
            }
        }

        override fun close() = channel.close()
    }
}
