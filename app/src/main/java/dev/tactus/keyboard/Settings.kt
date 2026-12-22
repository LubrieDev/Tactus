package dev.tactus.keyboard

import android.content.Context
import dev.tactus.core.Language
import java.util.Locale

/** The settings the user picks in the app. The keyboard reads them again every time it opens. */
class Settings(context: Context) {
    private val prefs = context.prefs()

    /** The dictionary's language. At first, English if the phone is in English. */
    var language: Language
        get() = when (prefs.getString(LANGUAGE, null)) {
            "en" -> Language.ENGLISH
            "es" -> Language.SPANISH
            else -> if (Locale.getDefault().language == "en") Language.ENGLISH else Language.SPANISH
        }
        set(value) = prefs.edit().putString(LANGUAGE, if (value == Language.ENGLISH) "en" else "es").apply()

    var suggestions: Boolean
        get() = prefs.getBoolean(SUGGESTIONS, true)
        set(value) = prefs.edit().putBoolean(SUGGESTIONS, value).apply()

    var autocorrect: Boolean
        get() = prefs.getBoolean(AUTOCORRECT, true)
        set(value) = prefs.edit().putBoolean(AUTOCORRECT, value).apply()

    var autoCaps: Boolean
        get() = prefs.getBoolean(AUTO_CAPS, true)
        set(value) = prefs.edit().putBoolean(AUTO_CAPS, value).apply()

    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean(DOUBLE_SPACE_PERIOD, true)
        set(value) = prefs.edit().putBoolean(DOUBLE_SPACE_PERIOD, value).apply()

    var textCounter: Boolean
        get() = prefs.getBoolean(TEXT_COUNTER, true)
        set(value) = prefs.edit().putBoolean(TEXT_COUNTER, value).apply()

    var keyHeight: KeyHeight
        get() = KeyHeight.entries.firstOrNull { it.name == prefs.getString(KEY_HEIGHT, null) } ?: KeyHeight.NORMAL
        set(value) = prefs.edit().putString(KEY_HEIGHT, value.name).apply()

    var longPress: LongPress
        get() = LongPress.entries.firstOrNull { it.name == prefs.getString(LONG_PRESS, null) } ?: LongPress.NORMAL
        set(value) = prefs.edit().putString(LONG_PRESS, value.name).apply()

    var signatureKey: Boolean
        get() = prefs.getBoolean(SIGNATURE_KEY, true)
        set(value) = prefs.edit().putBoolean(SIGNATURE_KEY, value).apply()

    var vibration: Boolean
        get() = prefs.getBoolean(VIBRATION, true)
        set(value) = prefs.edit().putBoolean(VIBRATION, value).apply()

    var sound: Boolean
        get() = prefs.getBoolean(SOUND, false)
        set(value) = prefs.edit().putBoolean(SOUND, value).apply()

    /** The typeface of the keys. */
    var glyphFont: GlyphFont
        get() = GlyphFont.of(prefs.getString(GLYPH_FONT, null))
        set(value) = prefs.edit().putString(GLYPH_FONT, value.id).apply()

    /** The name of the font the user added, for the selector. */
    var customFontName: String?
        get() = prefs.getString(CUSTOM_FONT_NAME, null)
        set(value) = prefs.edit().putString(CUSTOM_FONT_NAME, value).apply()

    /** An emoji key next to the comma. Off by default: not everyone wants it. */
    var emojis: Boolean
        get() = prefs.getBoolean(EMOJIS, false)
        set(value) = prefs.edit().putBoolean(EMOJIS, value).apply()

    var checkUpdates: Boolean
        get() = prefs.getBoolean(CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(CHECK_UPDATES, value).apply()

    /** Height of each row. Normal is Google's keyboard's. */
    enum class KeyHeight(val dp: Float) { LOW(42f), NORMAL(46f), HIGH(52f) }

    /** How long to hold a key to see its variants. Normal is Google's. */
    enum class LongPress(val ms: Long) { FAST(200L), NORMAL(300L), SLOW(450L) }

    companion object {
        const val LANGUAGE = "language"
        const val SUGGESTIONS = "suggestions"
        const val AUTOCORRECT = "autocorrect"
        const val AUTO_CAPS = "auto_caps"
        const val DOUBLE_SPACE_PERIOD = "double_space_period"
        const val TEXT_COUNTER = "text_counter"
        const val KEY_HEIGHT = "key_height"
        const val LONG_PRESS = "long_press"
        const val SIGNATURE_KEY = "signature_key"
        const val VIBRATION = "vibration"
        const val SOUND = "sound"
        const val GLYPH_FONT = "glyph_font"
        const val CUSTOM_FONT_NAME = "custom_font_name"
        const val EMOJIS = "emojis"
        const val CHECK_UPDATES = "check_updates"
        const val RECENT_EMOJIS = "recent_emojis"
    }
}
