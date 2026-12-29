package app.phonetube

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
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
import kotlin.concurrent.thread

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

        /** The folder says so meanwhile */
        @Volatile private var isJoining = false

        /**
         * The file is made while the user looks for it: a player shows nothing while it waits, and so would the folder
         * @return false when the phone has no file manager for it
         */
        fun show(context: Context, id: String): Boolean {
            isJoining = true
            thread {
                runCatching { join(context, id, null) }.onFailure { Log.w("PhoneTube", "Nothing ready for the folder: $id", it) }
                isJoining = false
                tellOfChange(context)
                // Once more when the Russian track is there
                Dubbing.prepare(context, id) { join(context, id, null) }
            }
            return open(context)
        }

        private fun open(context: Context): Boolean = MANAGERS.any { manager ->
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

        fun forgetJoined(context: Context, name: String) { File(joinedFolder(context), name).delete() }

        private fun part(context: Context, id: String, part: String) = Offline.file(context, "video-$id.$part")

        /** Only the last one is kept: it takes as much space as the video. A reader that has the old one open can finish */
        @Synchronized
        private fun join(context: Context, id: String, signal: CancellationSignal?): File {
            val russian = Dubbing.ready(context, id)
            // Russian first: a player without a choice of tracks takes that one
            val parts = listOfNotNull(part(context, id, "video.mp4"), russian, part(context, id, "sound.mp4"))
            val joined = File(joinedFolder(context), "$id.mp4")
            if (joined.exists() && parts.all { it.lastModified() <= joined.lastModified() }) return joined

            joinedFolder(context).listFiles()?.forEach(File::delete)
            val unfinished = File(joined.path + ".part")
            try {
                Film.join(parts, russian, unfinished, signal)
            } catch (error: Exception) {
                unfinished.delete()
                // The only failure that the file manager expects
                throw FileNotFoundException("$id was not joined: $error")
            }
            check(unfinished.renameTo(joined)) { "The joined video was not kept" }
            return joined
        }
    }

    override fun onCreate() = true

    /** The ready videos by their ids */
    private fun videos(): Map<String, JSONObject> {
        val items = Offline.list(context!!)?.optJSONObject("items") ?: return emptyMap()
        return items.keys().asSequence().map(items::getJSONObject)
            .filter { it.optString("kind") == "video" && it.optString("state") == "done" }.associateBy { it.getString("id") }
    }

    private fun part(id: String, part: String) = part(context!!, id, part)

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
            val videos = videos()
            videos.forEach { (id, video) -> addVideo(id, video) }
            val info = when {
                isJoining -> R.string.file_waiting
                videos.keys.any { Dubbing.isExpected(context!!, it) } -> R.string.russian_track_waiting
                else -> null
            }
            extras = Bundle().apply {
                putBoolean(DocumentsContract.EXTRA_LOADING, isJoining)
                if (info != null) putString(DocumentsContract.EXTRA_INFO, context!!.getString(info))
            }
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
        // The Russian track is not started here: Android kills an app that works hard and is open only for its folder
        return ParcelFileDescriptor.open(join(context!!, documentId, signal), ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
