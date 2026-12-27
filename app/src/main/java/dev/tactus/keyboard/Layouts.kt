package dev.tactus.keyboard

import dev.tactus.core.Language

sealed interface KeyCode {
    data class Text(val value: String) : KeyCode
    data object Shift : KeyCode
    data object Backspace : KeyCode
    data object Space : KeyCode
    data object Enter : KeyCode
    data object ToSymbols : KeyCode
    data object ToMoreSymbols : KeyCode
    data object ToLetters : KeyCode
    data object Emoji : KeyCode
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

/** Rows add up to 10 width units so the keys line up; a shorter one is centred. */
object Layouts {

    // The ñ is also on the n, which is the only place it has in English; the engine also
    // reads an n as ñ ("ano" → "año"). It goes before the layouts, which use it when they
    // are created.
    private val MORE = mapOf(
        "a" to "áàäâãåąæāª", "e" to "éèëêēęėě", "i" to "íïìîīį", "o" to "óöòôõōœøºơ", "u" to "úüùûūŭ",
        "n" to "ñńň", "c" to "çčćĉ", "w" to "ŵẁẃẅ", "r" to "ŕřŗ", "t" to "þťŧţț", "y" to "ýÿỳŷ",
        "s" to "ßśšŝ§", "d" to "ðďđḍ", "g" to "ğĝǵǧ", "h" to "ĥḥ", "j" to "ĵ", "k" to "ķƙ",
        "l" to "łĺļľŀ", "z" to "źżž",
        "1" to "½⅓¼⅕⅙⅐⅛⅑⅒", "2" to "⅔⅖", "3" to "¾⅗⅜", "4" to "⅘", "5" to "⅚⅝", "7" to "⅞", "0" to "∅ⁿ",
        "?" to "¿‽", "!" to "¡", "$" to "€£¥¢₹₱₩₽", "-" to "_–—·", "\"" to "«»“”„", "'" to "‘’‚‹›",
        "%" to "‰℅", "(" to "[{<", ")" to "]}>", "/" to "\\|", "*" to "•×÷★†‡", "+" to "±",
        "#" to "№", "." to "…", "," to ";", "=" to "≠≈∞", "<" to "≤«‹⟨", ">" to "≥»›⟩",
        "•" to "♣♠♪♥♦", "π" to "ΩΠμ", "¶" to "§", "^" to "←↑↓→", "°" to "′″", "{" to "(", "}" to ")",
    )

    val lettersSpanish: KeyboardLayout = letters("asdfghjklñ", emoji = false)

    /** Without the ñ: the middle row has 9 keys, centred. */
    val lettersEnglish: KeyboardLayout = letters("asdfghjkl", emoji = false)

    // The same with an emoji key next to the comma, for those who turn it on.
    private val lettersSpanishEmoji: KeyboardLayout = letters("asdfghjklñ", emoji = true)
    private val lettersEnglishEmoji: KeyboardLayout = letters("asdfghjkl", emoji = true)

    fun letters(language: Language, emoji: Boolean = false): KeyboardLayout = when {
        language == Language.ENGLISH -> if (emoji) lettersEnglishEmoji else lettersEnglish
        else -> if (emoji) lettersSpanishEmoji else lettersSpanish
    }

    fun isLetters(layout: KeyboardLayout) = isSpanishLetters(layout) || isEnglishLetters(layout)

    fun isSpanishLetters(layout: KeyboardLayout) = layout === lettersSpanish || layout === lettersSpanishEmoji

    fun isEnglishLetters(layout: KeyboardLayout) = layout === lettersEnglish || layout === lettersEnglishEmoji

    private fun letters(middleRow: String, emoji: Boolean): KeyboardLayout = listOf(
        chars("qwertyuiop"),
        chars(middleRow),
        listOf(KeyDef(KeyCode.Shift, "⇧", 1.5f)) + chars("zxcvbnm") +
            KeyDef(KeyCode.Backspace, "⌫", 1.5f),
        bottomRow(KeyDef(KeyCode.ToSymbols, "?123", 1.5f), emoji = emoji),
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
        // The angle brackets flank the space bar here, where the other pages have comma and period.
        bottomRow(KeyDef(KeyCode.ToLetters, "ABC", 1.5f), left = "<", right = ">"),
    )

    private fun bottomRow(
        layerSwitch: KeyDef, left: String = ",", right: String = ".", emoji: Boolean = false,
    ) = buildList {
        add(layerSwitch)
        add(char(left))
        if (emoji) add(KeyDef(KeyCode.Emoji, "☺"))
        add(KeyDef(KeyCode.Space, "", if (emoji) 4f else 5f))
        add(char(right))
        add(KeyDef(KeyCode.Enter, "⏎", 1.5f))
    }

    private fun char(c: String) = KeyDef(KeyCode.Text(c), c, more = MORE[c].orEmpty().map { it.toString() })

    private fun chars(s: String) = s.map { char(it.toString()) }
}
