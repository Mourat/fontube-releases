package app.phonetube

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Makes the file of a saved video one that every player can open (ISO/IEC 14496-12), without a second copy of the picture.
 * The file begins with START, which hides the video as it was loaded: to other players it is only data ("mdat"), the app itself
 * reads it from `video()` on. finish() puts the sounds and one table of all frames ("moov") behind it. It only adds to the file,
 * so that a player that has it open is not disturbed.
 * Reads what a download brings (fragments, "moof") and what MediaMuxer writes for a sound (tables, "stbl"), each with one track.
 */
object Film {
    /** Of the times that belong to the whole film */
    private const val SCALE = 1000L
    private val TYPE = bytes { box("ftyp") { writeBytes("isom"); writeInt(0x200); writeBytes("isomiso2mp41mp42") } }
    /** Its last 8 bytes are the size of the video with its header, 0 until all of it is there */
    private val START = TYPE + bytes { writeInt(1); writeBytes("mdat"); writeLong(0) }

    fun start(video: File) = video.writeBytes(START)

    /** Where the video as it was loaded begins and ends */
    fun video(file: File): Pair<Long, Long> = RandomAccessFile(file, "r").use { it.video() ?: (0L to it.length()) }

    /** @return null for a video that was saved before the files began with START */
    private fun RandomAccessFile.video(): Pair<Long, Long>? {
        val start = ByteArray(START.size)
        if (length() < start.size) return null
        seek(0); readFully(start)
        val size = ByteBuffer.wrap(start).getLong(START.size - 8)
        if (!start.copyOf(START.size - 8).contentEquals(START.copyOf(START.size - 8))) return null
        return START.size.toLong() to if (size == 0L) length() else TYPE.size + size
    }

    /** Name, begin and end of the whole boxes */
    private fun RandomAccessFile.boxes(from: Long): List<Triple<String, Long, Long>> {
        val found = mutableListOf<Triple<String, Long, Long>>()
        var at = from
        while (at + 8 <= length()) {
            seek(at)
            val size = readInt().toLong() and 0xffffffffL
            val name = ByteArray(4).also(::readFully).decodeToString()
            if (size < 8 || at + size > length()) break
            found += Triple(name, at, at + size)
            at += size
        }
        return found
    }

    /** @return how many tracks other players see, 0 when the file is not finished */
    fun tracks(video: File): Int = if (!video.exists()) 0 else RandomAccessFile(video, "r").use { file ->
        val (name, from, to) = file.video()?.let { file.boxes(it.second).lastOrNull() } ?: return 0
        if (name != "moov") return 0
        val table = ByteArray((to - from).toInt())
        file.seek(from); file.readFully(table)
        Box("moov", ByteBuffer.wrap(table), 8).boxes().count { it.name == "trak" }
    }

    /** @param russian comes before the original: a player without a choice of tracks takes the first one */
    @Synchronized
    fun finish(video: File, sound: File, russian: File?) {
        if (RandomAccessFile(video, "r").use { it.video() } == null) {
            val changed = File(video.path + ".part")
            FileOutputStream(changed).use { out -> out.write(START); FileInputStream(video).use { out.channel.append(it.channel) } }
            check(changed.renameTo(video)) { "The video was not changed" }
        }
        RandomAccessFile(video, "rw").use { file ->
            val (from, to) = file.video()!!
            file.seek(START.size - 8L); file.writeLong(to - TYPE.size)
            val known = file.boxes(to)
            // The phone may have gone off in the middle
            file.setLength(known.lastOrNull()?.third ?: to)
            // The original sound is the first that comes behind the video, and stays
            val soundAt = known.firstOrNull()?.second ?: file.add(sound)
            // shortcut: the track of a former voice stays in the file unused, make the file anew when that takes too much space
            val russianAt = russian?.let { file.add(it) }

            val sources = mutableListOf<Source>()
            try {
                sources += Source(video, from, to)
                if (russian != null) sources += Source(russian, shift = russianAt!! + 8)
                sources += Source(sound, shift = soundAt + 8)
                file.seek(file.length())
                file.write(bytes { movie(sources, if (russian == null) -1 else 1) })
            } finally {
                sources.forEach(Closeable::close)
            }
            file.fd.sync()
            // Only now the former table is no longer one
            known.filter { it.first == "moov" }.forEach { file.seek(it.second + 4); file.writeBytes("free") }
        }
    }

    /** A whole file as data at the end @return its place */
    private fun RandomAccessFile.add(sound: File): Long {
        val at = length()
        seek(at)
        writeInt((sound.length() + 8).toInt()); writeBytes("mdat")
        FileInputStream(sound).use { channel.append(it.channel) }
        return at
    }

    private fun FileChannel.append(from: FileChannel) {
        var done = 0L
        while (done < from.size()) {
            val count = from.transferTo(done, from.size() - done, this)
            check(count > 0) { "The file ends too early" }
            done += count
        }
    }

    private fun DataOutputStream.movie(sources: List<Source>, russian: Int) = box("moov") {
        box("mvhd") {
            writeInt(0); writeLong(0); writeInt(SCALE.toInt()); writeInt(sources.maxOf { it.milliseconds }.toInt())
            writeInt(0x10000); writeShort(0x100); write(ByteArray(10))
            for (value in intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) writeInt(value)
            write(ByteArray(24)); writeInt(sources.size + 1)
        }
        sources.forEachIndexed { i, source -> track(source, i, i == russian) }
    }

    private fun DataOutputStream.track(source: Source, i: Int, isRussian: Boolean) = box("trak") {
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
                box("stbl") { tables(source) }
            }
        }
    }

    private fun DataOutputStream.tables(source: Source) {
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
        box("co64") { writeInt(0); writeInt(source.pieces.size); source.pieces.forEach { writeLong(it.place) } }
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

    /** Frames that lie together @property place in the finished file */
    private class Piece(val place: Long, val count: Int)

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

    /** One track, in a part of a file @param shift from the places in this file to those in the finished one */
    private class Source(file: File, private val from: Long = 0, to: Long = file.length(), private val shift: Long = 0) : Closeable {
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
                var at = from
                while (at + 8 <= to) {
                    val head = read(at, minOf(16, to - at).toInt())
                    val size = when (val short = head.unsigned(0)) { 0L -> to - at; 1L -> head.getLong(8); else -> short }
                    check(size >= 8 && at + size <= to) { "Not a whole mp4" }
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
                val base = if (given and 1 != 0) (from + head.getLong(at)).also { at += 8 } else offset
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
                    var total = 0L
                    for (i in 0 until count) {
                        val duration = if (has and 0x100 != 0) read() else usual[0]
                        val size = if (has and 0x200 != 0) read() else usual[1]
                        val flags = if (has and 0x400 != 0) read() else first?.takeIf { i == 0 } ?: usual[2]
                        // 0x10000: needs other frames
                        add(duration, size, if (has and 0x800 != 0) read() else 0, flags and 0x10000 == 0)
                        total += size
                    }
                    if (count > 0) pieces += Piece(place + shift, count)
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
                repeat(count) {
                    add(times.next(), if (same != 0) same else lengths.getInt(12 + frame * 4), 0, true)
                    frame++
                }
                pieces += Piece(from + shift + if (isLong) places.getLong(8 + i * 8) else places.unsigned(8 + i * 4), count)
            }
        }

        override fun close() = channel.close()
    }
}
