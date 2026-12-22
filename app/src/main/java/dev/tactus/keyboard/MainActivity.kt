package dev.tactus.keyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS
import android.provider.Settings.Secure
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.tactus.core.Language
import dev.tactus.core.coreVersion
import kotlin.concurrent.thread

/**
 * The app: set Tactus up as the keyboard, try it and adjust it. It follows the hierarchy of an
 * Ordo page: header, status card and groups with the title outside the box.
 */
class MainActivity : Activity() {
    private companion object {
        const val PICK_FONT = 41
        const val EXPORT_BACKUP = 42
        const val IMPORT_BACKUP = 43
    }


    private val imm by lazy { getSystemService(InputMethodManager::class.java) }
    private val settings by lazy { Settings(this) }
    private val regular by lazy { resources.getFont(R.font.fluvent_sans_regular) }
    private val medium by lazy { resources.getFont(R.font.fluvent_sans_medium) }
    private val serif by lazy { resources.getFont(R.font.fluvent_serif_medium) }

    private lateinit var statusPill: TextView
    private lateinit var setupCard: View
    private lateinit var enableStep: Step
    private lateinit var selectStep: Step
    private lateinit var changeKeyboard: View
    private lateinit var autocorrectRow: Row
    private lateinit var typingLanguage: OrdoSegmented
    private lateinit var wordsSubtitle: TextView
    private lateinit var wordsButton: View
    private lateinit var updateCard: View
    private lateinit var updateTitle: TextView
    private lateinit var updateButton: Button

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = px(20f)
            setPadding(side, px(16f), side, px(32f))
        }
        column.addView(header())
        column.addView(updateCard().also { updateCard = it }, block(top = 20f))
        column.addView(setupCard().also { setupCard = it }, block(top = 20f))

        column.addView(groupTitle(R.string.group_try))
        column.addView(testField())

        column.addView(groupTitle(R.string.group_writing))
        autocorrectRow = switchRow(R.string.setting_autocorrect, R.string.setting_autocorrect_sub, settings.autocorrect) {
            settings.autocorrect = it
        }
        column.addView(
            box(
                segmentedRow(
                    R.string.setting_typing_language, R.string.setting_typing_language_sub,
                    listOf(R.string.language_spanish, R.string.language_english),
                    typingLanguageIndex(),
                    created = { typingLanguage = it },
                ) { settings.language = if (it == 1) Language.ENGLISH else Language.SPANISH },
                switchRow(R.string.setting_suggestions, R.string.setting_suggestions_sub, settings.suggestions) {
                    settings.suggestions = it
                    autocorrectRow.setEnabled(it)
                }.view,
                autocorrectRow.view,
                switchRow(R.string.setting_auto_caps, R.string.setting_auto_caps_sub, settings.autoCaps) {
                    settings.autoCaps = it
                }.view,
                switchRow(R.string.setting_double_space, R.string.setting_double_space_sub, settings.doubleSpacePeriod) {
                    settings.doubleSpacePeriod = it
                }.view,
                switchRow(R.string.setting_counter, R.string.setting_counter_sub, settings.textCounter) {
                    settings.textCounter = it
                }.view,
            ),
        )
        autocorrectRow.setEnabled(settings.suggestions)

        column.addView(groupTitle(R.string.group_keyboard))
        column.addView(
            box(
                segmentedRow(
                    R.string.setting_key_height, null,
                    listOf(R.string.key_height_low, R.string.key_height_normal, R.string.key_height_high),
                    settings.keyHeight.ordinal,
                ) { settings.keyHeight = Settings.KeyHeight.entries[it] },
                segmentedRow(
                    R.string.setting_long_press, R.string.setting_long_press_sub,
                    listOf(R.string.long_press_fast, R.string.long_press_normal, R.string.long_press_slow),
                    settings.longPress.ordinal,
                ) { settings.longPress = Settings.LongPress.entries[it] },
                glyphFontRow(),
                switchRow(R.string.setting_signature, R.string.setting_signature_sub, settings.signatureKey) {
                    settings.signatureKey = it
                }.view,
                switchRow(R.string.setting_emojis, R.string.setting_emojis_sub, settings.emojis) {
                    settings.emojis = it
                }.view,
            ),
        )

        column.addView(groupTitle(R.string.group_feedback))
        column.addView(
            box(
                switchRow(R.string.setting_vibration, R.string.setting_vibration_sub, settings.vibration) {
                    settings.vibration = it
                }.view,
                switchRow(R.string.setting_sound, R.string.setting_sound_sub, settings.sound) {
                    settings.sound = it
                }.view,
            ),
        )

        column.addView(groupTitle(R.string.group_learning))
        val words = actionRow(R.string.learning_words, "", R.string.learning_words_clear) {
            prefs().edit().remove(TactusIme.PREF_USER_WORDS).apply()
            toast(R.string.learning_words_cleared)
            updateWords()
        }
        wordsSubtitle = words.subtitle
        wordsButton = words.action
        column.addView(
            box(
                words.view,
                actionRow(R.string.learning_touch, getString(R.string.learning_touch_sub), R.string.learning_touch_reset) {
                    prefs().edit().remove(TactusIme.PREF_TOUCH_MODEL).apply()
                    toast(R.string.reset_touch_done)
                }.view,
            ),
        )

        column.addView(groupTitle(R.string.group_backup))
        column.addView(
            box(
                actionRow(
                    R.string.backup_export, getString(R.string.backup_export_sub), R.string.backup_export_button,
                ) { saveBackup() }.view,
                actionRow(
                    R.string.backup_import, getString(R.string.backup_import_sub), R.string.backup_import_button,
                ) { chooseBackup() }.view,
            ),
        )

        column.addView(groupTitle(R.string.group_language))
        column.addView(
            box(
                segmentedRow(
                    R.string.setting_language, R.string.setting_language_sub,
                    listOf(R.string.language_system, R.string.language_english, R.string.language_spanish),
                    AppLanguage.current(this).ordinal,
                ) { AppLanguage.set(this, AppLanguage.entries[it]) },
            ),
        )

        column.addView(groupTitle(R.string.group_updates))
        column.addView(
            box(
                switchRow(R.string.setting_updates, R.string.setting_updates_sub, settings.checkUpdates) {
                    settings.checkUpdates = it
                    if (it) checkForUpdate() else updateCard.visibility = View.GONE
                }.view,
            ),
        )

        column.addView(
            text(about(), 12f, R.color.key_hint).apply { gravity = Gravity.CENTER },
            block(top = 28f),
        )

        setContentView(
            ScrollView(this).apply {
                fitsSystemWindows = true
                isVerticalScrollBarEnabled = false
                addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            },
        )
        if (savedInstanceState == null) thread { Updater.cleanDownloads(this) }
    }

    /** Each time the app comes to the front, also when it was left in the background. */
    override fun onStart() {
        super.onStart()
        if (settings.checkUpdates) checkForUpdate()
    }

    private var checking = false

    /** Asks GitHub in the background; if there is a newer version, announces it at the top. */
    private fun checkForUpdate() {
        if (checking) return
        checking = true
        thread(name = "tactus-update-check") {
            val update = Updater.check(this)
            runOnUiThread {
                checking = false
                if (update != null && !isDestroyed && settings.checkUpdates) showUpdate(update)
            }
        }
    }

    /**
     * The new-version notice. Its button downloads and installs it when this copy can; otherwise
     * (a build of your own, or a release without an APK) it opens the release page.
     */
    private fun showUpdate(update: Updater.Update) {
        updateTitle.text = getString(R.string.update_available, update.version)
        val install = update.apk != null && Updater.canInstall(this)
        updateButton.setText(if (install) R.string.update_now else R.string.update_view)
        updateButton.setOnClickListener {
            if (install) {
                UpdateDialog(this, update).show()
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.page)))
            }
        }
        updateCard.visibility = View.VISIBLE
    }

    private fun updateCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(this@MainActivity, R.color.card_bg, 12f, R.color.key_border)
            setPadding(px(16f), px(12f), px(12f), px(12f))
            visibility = View.GONE
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        updateTitle = text("", 15f, R.color.key_text, medium)
        titles.addView(updateTitle)
        titles.addView(text(getString(R.string.update_available_sub), 13f, R.color.text_dim), block(top = 2f))
        card.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(12f) })
        updateButton = Button(this, null, 0, R.style.Tactus_Button_Primary)
        card.addView(updateButton, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)))
        return card
    }

    // Focus is used and not onResume: the keyboard picker is a dialog that does not pause the activity.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            updateStatus()
            updateWords()
            // A swipe over the space bar may have changed it.
            typingLanguage.select(typingLanguageIndex())
        }
    }

    private fun updateStatus() {
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val selected = Secure.getString(contentResolver, Secure.DEFAULT_INPUT_METHOD)?.startsWith("$packageName/") == true
        statusPill.setText(if (selected) R.string.status_active else R.string.status_inactive)
        statusPill.setTextColor(getColor(if (selected) R.color.accent_text else R.color.text_dim))
        statusPill.background = roundRect(this, if (selected) R.color.accent_tint else R.color.field_bg, 6f)
        setupCard.visibility = if (selected) View.GONE else View.VISIBLE
        changeKeyboard.visibility = if (selected) View.VISIBLE else View.GONE
        enableStep.setDone(enabled)
        selectStep.setDone(selected)
        selectStep.setAvailable(enabled)
    }

    private fun typingLanguageIndex() = if (settings.language == Language.ENGLISH) 1 else 0

    private fun updateWords() {
        val count = prefs().getString(TactusIme.PREF_USER_WORDS, null)
            ?.lines()?.count { it.isNotBlank() } ?: 0
        wordsSubtitle.text = if (count == 0) {
            getString(R.string.learning_words_none)
        } else {
            resources.getQuantityString(R.plurals.learning_words_count, count, count)
        }
        wordsButton.visibility = if (count == 0) View.GONE else View.VISIBLE
    }

    private fun header(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            ImageView(this).apply {
                setImageResource(R.mipmap.ic_launcher)
                contentDescription = null
            },
            LinearLayout.LayoutParams(px(56f), px(56f)).apply { marginStart = -px(6f) },
        )
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text(getString(R.string.app_name), 24f, R.color.key_text, serif))
        titles.addView(text(getString(R.string.main_tagline), 14f, R.color.text_dim))
        row.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(8f) })
        statusPill = text("", 12f, R.color.text_dim, medium).apply {
            setPadding(px(8f), px(3f), px(8f), px(3f))
        }
        row.addView(statusPill)
        return row
    }

    private fun setupCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(this@MainActivity, R.color.card_bg, 14f, R.color.key_border)
            setPadding(px(18f), px(18f), px(18f), px(10f))
        }
        card.addView(text(getString(R.string.setup_title), 17f, R.color.key_text, serif))
        card.addView(text(getString(R.string.setup_body), 14f, R.color.text_dim), block(top = 2f, bottom = 8f))
        enableStep = Step(1, R.string.setup_enable, R.string.setup_enable_button, primary = false) {
            startActivity(Intent(ACTION_INPUT_METHOD_SETTINGS))
        }
        selectStep = Step(2, R.string.setup_select, R.string.setup_select_button, primary = true) {
            imm.showInputMethodPicker()
        }
        card.addView(enableStep.view)
        card.addView(selectStep.view)
        return card
    }

    /** A setup step: number (or ✓ in accent when done), text and its button. */
    private inner class Step(number: Int, label: Int, button: Int, primary: Boolean, action: () -> Unit) {
        private val badge = text(number.toString(), 13f, R.color.key_text, medium).apply { gravity = Gravity.CENTER }
        private val check = ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.ic_check)
            setColorFilter(getColor(R.color.key_accent_text))
        }
        private val dot = FrameLayout(this@MainActivity).apply {
            addView(badge, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(check, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        private val labelView = text(getString(label), 15f, R.color.key_text)
        private val buttonView = Button(this@MainActivity, null, 0, if (primary) R.style.Tactus_Button_Primary else R.style.Tactus_Button).apply {
            setText(button)
            minWidth = px(84f)
            setOnClickListener { action() }
        }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56f)
            addView(dot, LinearLayout.LayoutParams(px(26f), px(26f)))
            addView(labelView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(12f); marginEnd = px(12f) })
            addView(buttonView, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)))
        }

        fun setDone(done: Boolean) {
            badge.visibility = if (done) View.INVISIBLE else View.VISIBLE
            check.visibility = if (done) View.VISIBLE else View.GONE
            dot.background = if (done) {
                roundRect(this@MainActivity, R.color.key_accent, 13f)
            } else {
                roundRect(this@MainActivity, R.color.field_bg, 13f, R.color.key_border)
            }
            labelView.setTextColor(getColor(if (done) R.color.text_dim else R.color.key_text))
            buttonView.visibility = if (done) View.INVISIBLE else View.VISIBLE
        }

        fun setAvailable(available: Boolean) {
            buttonView.isEnabled = available
            buttonView.alpha = if (available) 1f else 0.45f
        }
    }

    private fun testField(): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(
            EditText(this).apply {
                background = getDrawable(R.drawable.bg_field)
                gravity = Gravity.TOP or Gravity.START
                hint = getString(R.string.test_hint)
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                typeface = regular
                setPadding(px(12f), px(12f), px(12f), px(12f))
                setTextColor(getColor(R.color.key_text))
                setHintTextColor(getColor(R.color.key_hint))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )
        changeKeyboard = Button(this, null, 0, R.style.Tactus_Button_Link).apply {
            setText(R.string.change_keyboard)
            setOnClickListener { imm.showInputMethodPicker() }
        }
        wrap.addView(
            changeKeyboard,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = -px(8f); topMargin = px(4f) },
        )
        return wrap
    }

    private fun groupTitle(title: Int) = text(getString(title), 14f, R.color.text_dim, medium).apply {
        layoutParams = block(top = 26f, bottom = 8f).apply { marginStart = px(4f) }
    }

    /** Boxed list: radius 12, card surface, outer line and 1 px separators. */
    private fun box(vararg rows: View): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(this@MainActivity, R.color.card_bg, 12f, R.color.key_border)
            clipToOutline = true
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                box.addView(
                    View(this).apply { setBackgroundColor(getColor(R.color.key_border)) },
                    LinearLayout.LayoutParams(MATCH_PARENT, px(1f)).apply { marginStart = px(14f) },
                )
            }
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        return box
    }

    private class Row(val view: LinearLayout, private val switch: OrdoSwitch) {
        fun setEnabled(enabled: Boolean) {
            switch.isEnabled = enabled
            view.isEnabled = enabled
            view.alpha = if (enabled) 1f else 0.45f
        }
    }

    private fun rowBase(title: Int, subtitle: String): Pair<LinearLayout, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56f)
            setPadding(px(14f), px(10f), px(10f), px(10f))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text(getString(title), 15f, R.color.key_text))
        val sub = text(subtitle, 13f, R.color.text_dim)
        titles.addView(sub, block(top = 2f))
        row.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(12f) })
        return row to sub
    }

    /** Row with a switch: tapping anywhere on the row toggles it. */
    private fun switchRow(title: Int, subtitle: Int, value: Boolean, onChange: (Boolean) -> Unit): Row {
        val (row, _) = rowBase(title, getString(subtitle))
        val switch = OrdoSwitch(this).apply {
            setChecked(value)
            this.onChange = onChange
            contentDescription = getString(title)
        }
        row.addView(switch)
        row.background = getDrawable(selectable())
        row.setOnClickListener { if (switch.isEnabled) switch.performClick() }
        return Row(row, switch)
    }

    private fun segmentedRow(
        title: Int, subtitle: Int?, options: List<Int>, value: Int,
        created: (OrdoSegmented) -> Unit = {}, onSelect: (Int) -> Unit,
    ): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14f), px(12f), px(14f), px(14f))
        }
        column.addView(text(getString(title), 15f, R.color.key_text))
        if (subtitle != null) column.addView(text(getString(subtitle), 13f, R.color.text_dim), block(top = 2f))
        column.addView(
            OrdoSegmented(this, options.map(::getString)).apply {
                select(value)
                this.onSelect = onSelect
                created(this)
            },
            block(top = 10f),
        )
        return column
    }

    private lateinit var glyphHolder: FrameLayout

    /** The key typeface: Default, the one the user added (if any) and “+” to add one. */
    private fun glyphFontRow(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14f), px(12f), px(14f), px(14f))
        }
        column.addView(text(getString(R.string.setting_glyph_font), 15f, R.color.key_text))
        column.addView(text(getString(R.string.setting_glyph_font_sub), 13f, R.color.text_dim), block(top = 2f))
        glyphHolder = FrameLayout(this)
        column.addView(glyphHolder, block(top = 10f))
        showGlyphFont()
        return column
    }

    private fun showGlyphFont() {
        val custom = settings.customFontName?.takeIf { java.io.File(filesDir, "glyph_font.ttf").isFile }
        val labels = buildList {
            add(getString(R.string.glyph_font_default))
            if (custom != null) add(custom)
            add("+")
        }
        val plus = labels.lastIndex
        val chosen = when (settings.glyphFont) {
            GlyphFont.DEFAULT -> 0
            GlyphFont.CUSTOM -> if (custom != null) 1 else 0
        }
        glyphHolder.removeAllViews()
        glyphHolder.addView(
            OrdoSegmented(this, labels).apply {
                select(chosen)
                contentDescription = getString(R.string.setting_glyph_font)
                onSelect = { index ->
                    when {
                        index == plus -> {
                            // Back to what was chosen until a font is actually added.
                            select(chosen)
                            pickFont()
                        }
                        index == 0 -> settings.glyphFont = GlyphFont.DEFAULT
                        else -> settings.glyphFont = GlyphFont.CUSTOM
                    }
                    if (index != plus) showGlyphFont()
                }
            },
        )
    }

    private fun pickFont() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, PICK_FONT)
    }

    private fun saveBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "tactus-backup-${java.time.LocalDate.now()}.json")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, EXPORT_BACKUP)
    }

    private fun chooseBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, IMPORT_BACKUP)
    }

    private fun writeBackup(uri: Uri) = thread(name = "tactus-backup-export") {
        val saved = try {
            val json = Backup.export(this)
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } != null
        } catch (e: Exception) {
            false
        }
        runOnUiThread { toast(if (saved) R.string.backup_saved else R.string.backup_save_failed) }
    }

    /** At most [limit] bytes: a file longer than that is not a backup. */
    private fun readUpTo(input: java.io.InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun readBackup(uri: Uri) = thread(name = "tactus-backup-import") {
        val result = try {
            val bytes = contentResolver.openInputStream(uri)?.use { readUpTo(it, Backup.MAX_FILE_BYTES + 1) }
            if (bytes == null || bytes.size > Backup.MAX_FILE_BYTES) {
                Backup.Result.NOT_A_BACKUP
            } else {
                Backup.restore(this, String(bytes))
            }
        } catch (e: Exception) {
            Backup.Result.NOT_A_BACKUP
        }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (result == Backup.Result.RESTORED) {
                toast(R.string.backup_restored)
                // The controls were built with the old settings.
                recreate()
            } else {
                toast(R.string.backup_invalid)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            EXPORT_BACKUP -> { writeBackup(uri); return }
            IMPORT_BACKUP -> { readBackup(uri); return }
            PICK_FONT -> Unit
            else -> return
        }
        thread(name = "tactus-font-import") {
            val name = GlyphFonts.import(this, uri)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (name == null) {
                    toast(R.string.glyph_font_invalid)
                } else {
                    settings.customFontName = name
                    settings.glyphFont = GlyphFont.CUSTOM
                    showGlyphFont()
                }
            }
        }
    }

    private class ActionRow(val view: View, val subtitle: TextView, val action: View)

    private fun actionRow(title: Int, subtitle: String, action: Int, onClick: () -> Unit): ActionRow {
        val (row, sub) = rowBase(title, subtitle)
        val button = Button(this, null, 0, R.style.Tactus_Button).apply {
            setText(action)
            setOnClickListener { onClick() }
        }
        row.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)))
        return ActionRow(row, sub, button)
    }

    private fun text(value: String, sizeSp: Float, color: Int, face: android.graphics.Typeface = regular) =
        TextView(this).apply {
            text = value
            typeface = face
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(getColor(color))
        }

    private fun block(top: Float = 0f, bottom: Float = 0f) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = px(top)
            bottomMargin = px(bottom)
        }

    private fun selectable(): Int {
        val value = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        return value.resourceId
    }

    private fun about(): String {
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        // Calling the Rust engine here confirms that the native library loads.
        return try {
            getString(R.string.about, version, coreVersion())
        } catch (e: Throwable) {
            getString(R.string.core_error, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun px(dp: Float) = dp(dp).toInt()
}
