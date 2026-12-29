package app.phonetube

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream

/** A message of Google Cast: four bytes with the length, then a protobuf with a JSON text in it (cast_channel.proto of Chromium) */
class CastMessage(val from: String, val to: String, val namespace: String, val text: String) {
    fun write(output: OutputStream) {
        val body = ByteArrayOutputStream()
        // Version 0 and a text, not bytes
        body.number(1, 0)
        listOf(2 to from, 3 to to, 4 to namespace).forEach { (field, value) -> body.text(field, value) }
        body.number(5, 0)
        body.text(6, text)
        val size = body.size()
        output.write(byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) + body.toByteArray())
        output.flush()
    }

    companion object {
        private const val LIMIT = 1_000_000

        fun read(input: DataInputStream): CastMessage {
            val size = input.readInt()
            if (size !in 0..LIMIT) throw IOException("Not a message of Google Cast")
            val bytes = ByteArray(size).also(input::readFully)
            val texts = HashMap<Int, String>()
            var at = 0
            fun number(): Int {
                var value = 0L
                var shift = 0
                while (true) {
                    if (at >= size || shift > 63) throw IOException("Broken message")
                    val byte = bytes[at++].toInt()
                    value = value or ((byte and 0x7f).toLong() shl shift)
                    if (byte >= 0) return value.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    shift += 7
                }
            }
            while (at < size) {
                val tag = number()
                when (tag and 7) {
                    0 -> number()
                    2 -> {
                        val length = number()
                        if (length > size - at) throw IOException("Broken message")
                        texts[tag ushr 3] = String(bytes, at, length)
                        at += length
                    }
                    else -> throw IOException("Unknown field")
                }
            }
            return CastMessage(texts[2].orEmpty(), texts[3].orEmpty(), texts[4].orEmpty(), texts[6].orEmpty())
        }

        private fun ByteArrayOutputStream.varint(value: Int) {
            var rest = value
            while (rest > 0x7f) { write(rest and 0x7f or 0x80); rest = rest ushr 7 }
            write(rest)
        }

        private fun ByteArrayOutputStream.number(field: Int, value: Int) { varint(field shl 3); varint(value) }

        private fun ByteArrayOutputStream.text(field: Int, value: String) {
            val bytes = value.toByteArray()
            varint(field shl 3 or 2); varint(bytes.size); write(bytes)
        }
    }
}
