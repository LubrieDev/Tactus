package dev.tactus.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import dev.tactus.core.TextStats
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Keeps the [CounterRow] up to date. It only reads the field while the row is on screen,
 * once the typing pauses, and counts off the main thread. Neither the text nor the counts
 * are stored.
 */
class TextCounter(private val context: Context, private val connection: () -> InputConnection?) {

    /** Where to show the counts; null while the counter is not on screen. */
    var row: CounterRow? = null
        set(value) {
            if (field === value) return
            field = value
            handler.removeCallbacks(read)
            // Whatever was being counted no longer matters.
            generation++
            counted = null
            if (value != null) {
                value.show(null, selection = false, partial = false)
                handler.post(read)
            }
        }

    private data class Snapshot(val text: String, val selection: Boolean, val partial: Boolean)

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val stats = TextStats()
    private var generation = 0
    private var counted: Snapshot? = null
    // Only the worker touches it.
    private var loaded = false
    private val read = Runnable(::readAndCount)

    /** The text or the selection may have changed. */
    fun refresh() {
        if (row == null) return
        handler.removeCallbacks(read)
        handler.postDelayed(read, PAUSE_MS)
    }

    /** Gives the tokenizer back while nobody is looking; it is loaded again when needed. */
    fun trimMemory() {
        if (row != null) return
        worker.execute {
            stats.unloadTokenizer()
            loaded = false
        }
    }

    fun close() {
        row = null
        worker.execute { stats.close() }
        worker.shutdown()
    }

    private fun readAndCount() {
        val snapshot = snapshot()
        if (snapshot == counted) return
        counted = snapshot
        val current = ++generation
        if (snapshot == null) {
            row?.show(null, selection = false, partial = false)
            return
        }
        worker.execute {
            if (!loaded) loaded = load()
            val counts = stats.count(snapshot.text)
            handler.post {
                if (current == generation) row?.show(counts, snapshot.selection, snapshot.partial)
            }
        }
    }

    /** The selected text if there is a selection, the whole field if not. Null if the app hands over nothing. */
    private fun snapshot(): Snapshot? {
        val ic = connection() ?: return null
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        val whole = extracted?.text
        if (extracted != null && whole != null) {
            val start = minOf(extracted.selectionStart, extracted.selectionEnd).coerceIn(0, whole.length)
            val end = maxOf(extracted.selectionStart, extracted.selectionEnd).coerceIn(0, whole.length)
            val selection = start != end
            val partial = !selection && (extracted.startOffset > 0 || extracted.partialStartOffset >= 0)
            return limited(if (selection) whole.subSequence(start, end) else whole, selection, partial)
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) return limited(selected, selection = true, partial = false)
        val before = ic.getTextBeforeCursor(MAX_CHARS, 0)
        val after = ic.getTextAfterCursor(MAX_CHARS, 0)
        if (before == null && after == null) return null
        return limited(before?.toString().orEmpty() + after?.toString().orEmpty(), selection = false, partial = false)
    }

    private fun limited(text: CharSequence, selection: Boolean, partial: Boolean): Snapshot {
        if (text.length <= MAX_CHARS) return Snapshot(text.toString(), selection, partial)
        // Not through the middle of a surrogate pair.
        val end = if (Character.isHighSurrogate(text[MAX_CHARS - 1])) MAX_CHARS - 1 else MAX_CHARS
        return Snapshot(text.substring(0, end), selection, partial = true)
    }

    /** Without the tokenizer, words and characters are still counted. */
    private fun load(): Boolean = try {
        context.assets.openFd(VOCABULARY).use {
            stats.loadTokenizer(it.parcelFileDescriptor.fd, it.startOffset.toULong(), it.length.toULong())
        }
    } catch (e: IOException) {
        Log.w("Tactus", "Cannot open the tokenizer vocabulary", e)
        false
    }

    private companion object {
        const val PAUSE_MS = 150L
        const val MAX_CHARS = 100_000
        const val VOCABULARY = "o200k_base.bin"
    }
}
