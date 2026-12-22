package dev.tactus.keyboard

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** Which typeface the keys' letters and labels are drawn in. */
enum class GlyphFont(val id: String) {
    DEFAULT("default"), CUSTOM("custom");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * The typeface of the keys: Tactus' own (Fluvent Sans) or a `.ttf`/`.otf` the user adds. The added one is copied into the app's private folder, so the original can be moved or
 * deleted; there is only one, a new one replaces it. Letters it lacks fall back to the system's.
 */
object GlyphFonts {
    /** A bigger file is not a keyboard typeface. */
    private const val MAX_BYTES = 20L * 1024 * 1024

    private var cached: Triple<GlyphFont, Long, Typeface?>? = null

    private fun file(context: Context) = File(context.filesDir, "glyph_font.ttf")

    /** The typeface to draw with, or `null` for the default. */
    fun resolve(context: Context, settings: Settings): Typeface? {
        val choice = settings.glyphFont
        val stamp = if (choice == GlyphFont.CUSTOM) file(context).lastModified() else 0L
        cached?.takeIf { it.first == choice && it.second == stamp }?.let { return it.third }
        val face = when (choice) {
            GlyphFont.DEFAULT -> null
            GlyphFont.CUSTOM -> file(context).takeIf { it.isFile }?.let { load(it) }
        }
        cached = Triple(choice, stamp, face)
        return face
    }

    private fun load(file: File): Typeface? = try {
        Typeface.Builder(file).build()
    } catch (e: Exception) {
        null
    }

    /** Whether the first bytes are those of a TrueType or OpenType font (or a collection). */
    private fun looksLikeFont(file: File): Boolean {
        val head = ByteArray(4)
        if (file.inputStream().use { it.read(head) } != 4) return false
        val tag = String(head, Charsets.ISO_8859_1)
        return tag == "\u0000\u0001\u0000\u0000" || tag == "OTTO" || tag == "true" || tag == "ttcf"
    }

    /**
     * Copies the font at [uri] as the user's one. Blocks: call it off the main thread.
     * Returns the name to show for it, or `null` if the file is not a usable font.
     */
    fun import(context: Context, uri: Uri): String? {
        val temp = File(context.filesDir, "glyph_font.tmp")
        try {
            var total = 0L
            (context.contentResolver.openInputStream(uri) ?: return null).use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return null
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (total == 0L || !looksLikeFont(temp) || load(temp) == null) return null
            val target = file(context)
            target.delete()
            if (!temp.renameTo(target)) return null
            return displayName(context, uri)
        } catch (e: Exception) {
            return null
        } finally {
            temp.delete()
        }
    }

    fun exists(context: Context) = file(context).isFile

    /** The bytes of the added font, to put in a backup; `null` if there is none. */
    fun bytes(context: Context): ByteArray? = file(context).takeIf { it.isFile }?.readBytes()

    /** Installs a font from a backup. Blocks. Returns whether it was a usable font. */
    fun restore(context: Context, data: ByteArray): Boolean {
        if (data.isEmpty() || data.size > MAX_BYTES) return false
        val temp = File(context.filesDir, "glyph_font.tmp")
        try {
            temp.writeBytes(data)
            if (!looksLikeFont(temp) || load(temp) == null) return false
            val target = file(context)
            target.delete()
            return temp.renameTo(target)
        } catch (e: Exception) {
            return false
        } finally {
            temp.delete()
        }
    }

    private fun displayName(context: Context, uri: Uri): String {
        val name = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return name?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: context.getString(R.string.glyph_font_mine)
    }
}
