package dev.tactus.keyboard

sealed interface KeyCode {
    data class Text(val value: String) : KeyCode
    data object Shift : KeyCode
    data object Backspace : KeyCode
    data object Space : KeyCode
    data object Enter : KeyCode
    data object ToSymbols : KeyCode
    data object ToMoreSymbols : KeyCode
    data object ToLetters : KeyCode
}

/**
 * `weight` is the key's relative width (1 = normal key). `more` is what it offers on
 * long press; the first option is chosen when it opens.
 */
data class KeyDef(
    val code: KeyCode,
    val label: String,
    val weight: Float = 1f,
    val more: List<String> = emptyList(),
) {
    val isFunction: Boolean get() = code !is KeyCode.Text && code != KeyCode.Space

    val id: String get() = (code as? KeyCode.Text)?.value ?: code.toString()
    val writes: Boolean get() = code is KeyCode.Text || code == KeyCode.Space || code == KeyCode.Enter
}

typealias KeyboardLayout = List<List<KeyDef>>

/** Each row adds up to 10 width units so the keys line up. */
object Layouts {

    // The ñ is also on the n: it is in the centre, while the ñ key forces the thumb
    // to stretch to the edge. It goes before the layouts, which use it when they are created.
    private val MORE = mapOf(
        "a" to "áàäâ", "e" to "éèëê", "i" to "íïìî", "o" to "óöòô", "u" to "úüùû",
        "n" to "ñ", "c" to "ç",
        "?" to "¿", "!" to "¡", "$" to "€£¥¢", "-" to "_–—", "\"" to "«»“”", "'" to "‘’",
        "%" to "‰", "(" to "[{<", ")" to "]}>", "/" to "\\|", "*" to "•×÷", "+" to "±",
        "." to "…", "," to ";", "=" to "≠≈", "<" to "≤", ">" to "≥",
    )

    val letters: KeyboardLayout = listOf(
        chars("qwertyuiop"),
        chars("asdfghjklñ"),
        listOf(KeyDef(KeyCode.Shift, "⇧", 1.5f)) + chars("zxcvbnm") +
            KeyDef(KeyCode.Backspace, "⌫", 1.5f),
        bottomRow(KeyDef(KeyCode.ToSymbols, "?123", 1.5f)),
    )

    val symbols: KeyboardLayout = listOf(
        chars("1234567890"),
        chars("@#$%&-+()/"),
        listOf(KeyDef(KeyCode.ToMoreSymbols, "=\\<", 1.5f)) + chars("*\"':;!?") +
            KeyDef(KeyCode.Backspace, "⌫", 1.5f),
        bottomRow(KeyDef(KeyCode.ToLetters, "ABC", 1.5f)),
    )

    val moreSymbols: KeyboardLayout = listOf(
        chars("~`|•√π÷×¶∆"),
        chars("£€¥¢^°={}\\"),
        listOf(KeyDef(KeyCode.ToSymbols, "?123", 1.5f)) + chars("_©®™✓[]") +
            KeyDef(KeyCode.Backspace, "⌫", 1.5f),
        bottomRow(KeyDef(KeyCode.ToLetters, "ABC", 1.5f)),
    )

    private fun bottomRow(layerSwitch: KeyDef) = listOf(
        layerSwitch,
        char(","),
        KeyDef(KeyCode.Space, "", 5f),
        char("."),
        KeyDef(KeyCode.Enter, "⏎", 1.5f),
    )

    private fun char(c: String) = KeyDef(KeyCode.Text(c), c, more = MORE[c].orEmpty().map { it.toString() })

    private fun chars(s: String) = s.map { char(it.toString()) }
}
