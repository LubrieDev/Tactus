package dev.tactus.keyboard

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/** One entry of the clipboard history. */
sealed interface Clip {
    /** What “removed” is remembered by, so that it does not come back while it is still on the system clipboard. */
    val key: String

    data class Text(val text: String) : Clip {
        override val key get() = text
    }

    /** An image copied to the clipboard, kept in the app's cache while it is in the history. */
    data class Image(val file: File, val mime: String, val origin: String, val thumb: Bitmap) : Clip {
        override val key get() = origin
    }
}

/**
 * The images of the history. Android only lets the keyboard read a copied image while it is on the
 * clipboard, so each one is copied into the cache (never to a place other apps can read) and
 * served from [ClipImageProvider] when the user pastes it. The folder is emptied whenever the
 * keyboard starts or stops: like the texts, the history does not survive it.
 */
object ClipImages {
    /** A bigger image is not kept. */
    const val MAX_BYTES = 8L * 1024 * 1024
    private const val THUMB_PX = 256
    private val NAME = Regex("[0-9a-f]{32}\\.[a-z0-9]{1,8}")

    private fun dir(context: Context) = File(context.cacheDir, "clips").apply { mkdirs() }

    fun uri(context: Context, file: File): Uri =
        Uri.Builder().scheme("content").authority("${context.packageName}.clipimages").appendPath(file.name).build()

    internal fun fileFor(context: Context, uri: Uri): File? {
        val name = uri.pathSegments.singleOrNull() ?: return null
        if (!NAME.matches(name)) return null
        return File(dir(context), name).takeIf { it.isFile }
    }

    /** Deletes every image kept. */
    fun clear(context: Context) {
        File(context.cacheDir, "clips").listFiles()?.forEach(File::delete)
    }

    fun delete(clip: Clip.Image) {
        clip.file.delete()
    }

    /**
     * Copies the image at [source] into the cache. Blocks: call it off the main thread.
     * `null` if it cannot be read, is too big or is not an image Android can show.
     */
    fun save(context: Context, source: Uri, mime: String): Clip.Image? {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: return null
        val folder = dir(context)
        val temp = File(folder, "tmp-${System.nanoTime()}")
        var created: File? = null
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            (context.contentResolver.openInputStream(source) ?: return null).use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return null
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (total == 0L) return null
            val name = digest.digest().joinToString("") { "%02x".format(it) }.take(32) + "." + extension.lowercase()
            val file = File(folder, name)
            if (!file.exists()) {
                if (!temp.renameTo(file)) return null
                created = file
            }
            val thumb = thumbnail(file) ?: run { created?.delete(); return null }
            return Clip.Image(file, mime, source.toString(), thumb)
        } catch (e: Exception) {
            // Unreadable, no permission, out of space: it simply does not enter the history.
            created?.delete()
            return null
        } finally {
            temp.delete()
        }
    }

    private fun thumbnail(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_PX) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/** Gives the app that receives a pasted image read access to that one file, and nothing else. */
class ClipImageProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val file = ClipImages.fileFor(context!!, uri) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? {
        val file = ClipImages.fileFor(context!!, uri) ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        val file = ClipImages.fileFor(context!!, uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else file.name })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) =
        throw UnsupportedOperationException()
}
