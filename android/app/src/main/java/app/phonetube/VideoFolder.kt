package app.phonetube

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Shows the saved videos as a folder in the file manager of Android. They stay in the storage of the app, and only reading is
 * possible: PhoneTube keeps the list. Picture and sound are apart there, so they are joined when somebody opens a video. A voice-over is a track of its own.
 */
class VideoFolder : DocumentsProvider() {
    companion object {
        private const val FOLDER = "videos"
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_ICON, Root.COLUMN_FLAGS)
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS
        )
        /** Other file managers may answer too, but do not know the folders of apps */
        private val MANAGERS = listOf("com.google.android.documentsui", "com.android.documentsui", null)

        private fun authority(context: Context) = "${context.packageName}.videos"

        /** @return false when the phone has no file manager for it */
        fun open(context: Context): Boolean = MANAGERS.any { manager ->
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(DocumentsContract.buildRootUri(authority(context), FOLDER), Root.MIME_TYPE_ITEM)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                .setPackage(manager)
            try { context.startActivity(intent); true } catch (_: ActivityNotFoundException) { false }
        }

        /** The file manager keeps what it has read until it hears of a change */
        fun tellOfChange(context: Context) =
            context.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(context), FOLDER), null)

        private fun joinedFolder(context: Context) = File(context.cacheDir, "joined").apply { mkdirs() }

        fun forgetJoined(context: Context) { joinedFolder(context).listFiles()?.forEach(File::delete) }
    }

    override fun onCreate() = true

    /** The ready videos by their ids */
    private fun videos(): Map<String, JSONObject> {
        val items = Offline.list(context!!)?.optJSONObject("items") ?: return emptyMap()
        return items.keys().asSequence().map(items::getJSONObject)
            .filter { it.optString("kind") == "video" && it.optString("state") == "done" }.associateBy { it.getString("id") }
    }

    private fun part(id: String, part: String) = Offline.file(context!!, "video-$id.$part")

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(projection ?: ROOT_COLUMNS).apply {
        newRow().add(Root.COLUMN_ROOT_ID, FOLDER).add(Root.COLUMN_DOCUMENT_ID, FOLDER)
            .add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name)).add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor = MatrixCursor(projection ?: COLUMNS).apply {
        if (documentId == FOLDER) {
            newRow().add(Document.COLUMN_DOCUMENT_ID, FOLDER).add(Document.COLUMN_DISPLAY_NAME, context!!.getString(R.string.app_name))
                .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR).add(Document.COLUMN_FLAGS, 0)
        } else {
            addVideo(documentId, videos()[documentId] ?: throw FileNotFoundException(documentId))
        }
    }

    override fun queryChildDocuments(parentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: COLUMNS).apply {
            videos().forEach { (id, video) -> addVideo(id, video) }
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(context!!), FOLDER))
        }

    private fun MatrixCursor.addVideo(id: String, video: JSONObject) {
        val title = video.optString("title").replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().take(120).ifEmpty { id }
        newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, "$title.mp4")
            .add(Document.COLUMN_MIME_TYPE, "video/mp4").add(Document.COLUMN_SIZE, listOf("video.mp4", "sound.mp4", "russian.m4a").sumOf { part(id, it).length() })
            .add(Document.COLUMN_LAST_MODIFIED, part(id, "video.mp4").lastModified())
            .add(Document.COLUMN_FLAGS, if (part(id, "jpg").exists()) Document.FLAG_SUPPORTS_THUMBNAIL else 0)
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point?, signal: CancellationSignal?) =
        AssetFileDescriptor(ParcelFileDescriptor.open(part(documentId, "jpg"), ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH)

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r" || documentId !in videos()) throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(join(documentId, signal), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /**
     * The muxer turns every track on, and some players then play both sounds at once. So the sounds become a group of which one
     * is played, and only the first is on. Places in the header of a track ("tkhd"): ISO/IEC 14496-12, 8.3.2.
     */
    private fun markMainSound(video: File) = RandomAccessFile(video, "rw").use { file ->
        /** Begin and end of each */
        fun boxes(from: Long, to: Long, name: String): List<Pair<Long, Long>> {
            val found = mutableListOf<Pair<Long, Long>>()
            var at = from
            while (at < to) {
                file.seek(at)
                val short = file.readInt().toLong() and 0xffffffffL
                val type = ByteArray(4).also(file::readFully).decodeToString()
                // 1: the size follows the name
                val size = if (short == 1L) file.readLong() else short
                check(size >= 8) { "Not a box" }
                if (type == name) found += at to at + size
                at += size
            }
            return found
        }

        val (moov, end) = boxes(0, file.length(), "moov").single()
        boxes(moov + 8, end, "trak").drop(1).forEachIndexed { i, (track, trackEnd) ->
            val header = boxes(track + 8, trackEnd, "tkhd").single().first
            file.seek(header + 8)
            val isLong = file.readByte() == 1.toByte()
            // 1: on, 2: part of the film
            file.write(byteArrayOf(0, 0, if (i == 0) 3 else 2))
            file.seek(header + if (isLong) 54 else 42)
            file.writeShort(1)
        }
    }

    /** Only the last one is kept: it takes as much space as the video. A reader that has the old one open can finish */
    @Synchronized
    private fun join(id: String, signal: CancellationSignal?): File {
        val russian = try {
            Dubbing.track(context!!, id, signal)
        } catch (error: Exception) {
            signal?.throwIfCanceled()
            Log.w("PhoneTube", "No Russian track for $id", error)
            null
        }
        // Russian first: a player without a choice of tracks takes that one
        val parts = listOfNotNull(part(id, "video.mp4"), russian, part(id, "sound.mp4"))
        val joined = File(joinedFolder(context!!), "$id.mp4")
        if (joined.exists() && parts.all { it.lastModified() <= joined.lastModified() }) return joined

        forgetJoined(context!!)
        val unfinished = File(joined.path + ".part")
        val sources = parts.map { MediaExtractor() }
        val muxer = MediaMuxer(unfinished.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val tracks = sources.mapIndexed { i, source ->
                source.setDataSource(parts[i].path)
                source.selectTrack(0)
                muxer.addTrack(source.getTrackFormat(0).apply { if (parts[i] == russian) setString(MediaFormat.KEY_LANGUAGE, "rus") })
            }
            muxer.start()
            // Far more than the largest picture of a 4K video takes
            val buffer = ByteBuffer.allocate(8 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                signal?.throwIfCanceled()
                // In the order of time, as a player reads them. At the end the time is -1
                val source = sources.filter { it.sampleTime >= 0 }.minByOrNull { it.sampleTime } ?: break
                val isKey = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, source.readSampleData(buffer, 0), source.sampleTime, if (isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(tracks[sources.indexOf(source)], buffer, info)
                source.advance()
            }
            muxer.stop()
            if (russian != null) markMainSound(unfinished)
        } catch (error: Exception) {
            unfinished.delete()
            // The only failure that the file manager expects
            throw FileNotFoundException("$id was not joined: $error")
        } finally {
            sources.forEach(MediaExtractor::release)
            muxer.release()
        }
        check(unfinished.renameTo(joined)) { "The joined video was not kept" }
        return joined
    }
}
