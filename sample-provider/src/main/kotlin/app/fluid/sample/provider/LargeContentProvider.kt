package app.fluid.sample.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor

/**
 * Sample content provider serving generated large content through a content URI.
 *
 * This is the URI/file-descriptor handoff path required by CORE.md §5: the capability result
 * carries the URI across Binder (small payload), and the caller reads the bytes through the
 * content resolver instead of through the Binder transaction. Content is harmless generated
 * text, so the provider is exported read-only for the sample.
 */
class LargeContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        check(mode == "r") { "Read-only provider" }
        // Generated on read so no binary fixture ships in the APK.
        val (fds) = ParcelFileDescriptor.createPipe().let { Pair(arrayOf(it[0], it[1]), it) }
        val read = fds[0]
        val write = fds[1]
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    var written = 0
                    val chunk = LARGE_CONTENT_CHUNK.repeat(LARGE_CONTENT_CHUNK_REPEATS)
                    while (written < SIZE_BYTES) {
                        out.write(chunk.toByteArray())
                        written += chunk.length
                    }
                }
            } catch (e: Exception) {
                // Reader closed early; pipe broken is expected on cancel.
            }
        }.start()
        return read
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "text/plain"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "app.fluid.sample.provider.large"
        const val LARGE_CONTENT_URI = "content://app.fluid.sample.provider.large/report.txt"
        const val SIZE_BYTES = 200 * 1024
        const val MIME_TYPE = "text/plain"
        private const val LARGE_CONTENT_CHUNK =
            "Fluid large-content transport verification line. " +
                "This text travels through a content URI, never through Binder. "
        private const val LARGE_CONTENT_CHUNK_REPEATS = 64
    }
}
