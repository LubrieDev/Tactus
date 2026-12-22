package dev.tactus.keyboard

import android.content.Context
import android.util.Base64
import org.json.JSONException
import org.json.JSONObject

/**
 * A copy of what the user has set up and what Tactus has learned, in one JSON file they keep
 * wherever they like: the settings, the words they keep, where they tap and the key typeface
 * they added. The clipboard is not in it: it is never stored on disk.
 *
 * Reading is strict: only the keys listed here are applied, each one if its value is valid, so
 * a file from elsewhere, or edited by hand, cannot put anything else in the preferences.
 */
object Backup {
    private const val APP = "tactus"
    private const val FORMAT = 1

    /** Where the restore is noted, so a running keyboard reloads what it learned. */
    const val PREF_RESTORED = "backup_restored_at"

    private val BOOLEANS = listOf(
        Settings.SUGGESTIONS, Settings.AUTOCORRECT, Settings.AUTO_CAPS, Settings.DOUBLE_SPACE_PERIOD,
        Settings.TEXT_COUNTER, Settings.SIGNATURE_KEY, Settings.VIBRATION, Settings.SOUND,
        Settings.EMOJIS, Settings.CHECK_UPDATES,
    )

    /** Each choice, with the values that are valid for it. */
    private val CHOICES = mapOf(
        Settings.LANGUAGE to setOf("en", "es"),
        Settings.KEY_HEIGHT to Settings.KeyHeight.entries.map { it.name }.toSet(),
        Settings.LONG_PRESS to Settings.LongPress.entries.map { it.name }.toSet(),
        Settings.GLYPH_FONT to GlyphFont.entries.map { it.id }.toSet(),
    )

    /** Free text: what is learned, and the name of the added font. */
    private val TEXTS = listOf(
        TactusIme.PREF_TOUCH_MODEL, TactusIme.PREF_USER_WORDS, Settings.CUSTOM_FONT_NAME,
    )

    /** The largest file that is read, so a wrong one does not fill the memory. */
    const val MAX_FILE_BYTES = 40 * 1024 * 1024

    fun export(context: Context): String {
        val prefs = context.prefs()
        val values = JSONObject()
        for (key in BOOLEANS) if (prefs.contains(key)) values.put(key, prefs.getBoolean(key, false))
        for (key in CHOICES.keys + TEXTS) prefs.getString(key, null)?.let { values.put(key, it) }
        val root = JSONObject()
            .put("app", APP)
            .put("format", FORMAT)
            .put("version", context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty())
            .put("settings", values)
        GlyphFonts.bytes(context)?.let {
            root.put("font", Base64.encodeToString(it, Base64.NO_WRAP))
        }
        return root.toString(2)
    }

    /** What happened when a file was read. */
    enum class Result { RESTORED, NOT_A_BACKUP }

    /** Blocks (it may write a font): call it off the main thread. */
    fun restore(context: Context, json: String): Result {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return Result.NOT_A_BACKUP
        }
        if (root.optString("app") != APP || root.optInt("format", 0) !in 1..FORMAT) return Result.NOT_A_BACKUP
        val values = root.optJSONObject("settings") ?: return Result.NOT_A_BACKUP

        val prefs = context.prefs()
        val hasFont = root.has("font") && try {
            GlyphFonts.restore(context, Base64.decode(root.getString("font"), Base64.DEFAULT))
        } catch (e: IllegalArgumentException) {
            false
        }
        val edit = prefs.edit()
        for (key in BOOLEANS) {
            if (values.has(key) && values.get(key) is Boolean) edit.putBoolean(key, values.getBoolean(key))
        }
        for ((key, valid) in CHOICES) {
            val value = values.optString(key, "")
            if (value in valid) edit.putString(key, value)
        }
        for (key in TEXTS) {
            if (values.has(key) && values.get(key) is String) edit.putString(key, values.getString(key))
        }
        // A typeface that did not come along cannot be the chosen one.
        if (!hasFont && !GlyphFonts.exists(context)) {
            edit.putString(Settings.GLYPH_FONT, GlyphFont.DEFAULT.id).remove(Settings.CUSTOM_FONT_NAME)
        }
        edit.putLong(PREF_RESTORED, System.currentTimeMillis())
        edit.apply()
        return Result.RESTORED
    }
}
