package dev.tactus.keyboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import dev.tactus.core.EditAction
import dev.tactus.core.Key
import dev.tactus.core.KeyAlternative
import dev.tactus.core.KeyboardEngine
import dev.tactus.core.Language
import dev.tactus.core.ShiftState
import dev.tactus.core.TouchModel

class TactusIme : InputMethodService() {

    private lateinit var engine: KeyboardEngine
    private lateinit var touchModel: TouchModel
    private lateinit var settings: Settings
    /** When the last space was pressed, if it was the last key: two in a row type a period. */
    private var lastSpaceAt = 0L

    // The settings app deletes the preference to reset; without this, the model in
    // memory would write it back when the keyboard closes.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == PREF_TOUCH_MODEL && !prefs.contains(PREF_TOUCH_MODEL)) touchModel.reset()
        if (key == PREF_USER_WORDS && !prefs.contains(PREF_USER_WORDS)) engine.importUserWords("")
        // A backup was restored: what it brought replaces what is in memory, which would
        // otherwise be written over it when the keyboard closes.
        if (key == Backup.PREF_RESTORED) {
            touchModel.reset()
            prefs.getString(PREF_TOUCH_MODEL, null)?.let(touchModel::importState)
            engine.importUserWords(prefs.getString(PREF_USER_WORDS, null).orEmpty())
        }
    }
    private var keyboardView: KeyboardView? = null
    private var suggestionStrip: SuggestionStrip? = null
    private var clipboardPanel: ClipboardPanel? = null
    private var emojiPanel: EmojiPanel? = null
    private lateinit var counter: TextCounter
    private var selectionEnd = 0
    /** Where the cursor was before Select all, to go back there on cancel. */
    private var cursorBeforeSelectAll: Int? = null
    private var keysSinceSave = 0

    // Memory only: what is copied may be private and must not be stored on disk.
    private val clipHistory = ArrayDeque<Clip>()
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { rememberClip(copied = true) }

    // What the user removed is still on the system clipboard: without this, it would come
    // back when the panel opens. A new copy does bring it back.
    private val dismissedClips = mutableSetOf<String>()

    // Copying an image into the cache takes a moment: it is done off the main thread.
    private val imageWorker = java.util.concurrent.Executors.newSingleThreadExecutor()

    // What “Clear all” deleted, so that Undo also restores it in fields without their own
    // history. It is forgotten as soon as anything else is done.
    private var clearedText: String? = null

    /** The app language the keys were built in, to rebuild them only when it changes. */
    private var language: AppLanguage? = null

    override fun onCreate() {
        super.onCreate()
        language = AppLanguage.current(this)
        AppLanguage.applyTo(this)
        engine = KeyboardEngine()
        touchModel = TouchModel()
        settings = Settings(this)
        counter = TextCounter(this) { currentInputConnection }
        prefs().getString(PREF_TOUCH_MODEL, null)?.let(touchModel::importState)
        prefs().getString(PREF_USER_WORDS, null)?.let(engine::importUserWords)
        prefs().registerOnSharedPreferenceChangeListener(prefsListener)
        clipboard?.addPrimaryClipChangedListener(clipListener)
        // What a previous run left behind is not in the history.
        ClipImages.clear(this)
    }

    override fun onDestroy() {
        // super.onDestroy() can still call onFinishInputView, which uses the engine:
        // it is released afterwards.
        super.onDestroy()
        prefs().unregisterOnSharedPreferenceChangeListener(prefsListener)
        clipboard?.removePrimaryClipChangedListener(clipListener)
        imageWorker.shutdownNow()
        ClipImages.clear(this)
        saveLearning()
        counter.close()
        touchModel.close()
        engine.close()
    }

    // A system change (rotation, dark mode) resets the resources to the system language.
    override fun onConfigurationChanged(newConfig: Configuration) {
        AppLanguage.applyTo(this)
        super.onConfigurationChanged(newConfig)
    }

    override fun onCreateInputView(): View {
        // The row of a previous view is gone.
        counter.row = null
        val strip = SuggestionStrip(this).apply {
            onPick = ::onSuggestionPicked
            onTool = ::onTool
            onCounterShown = { shown ->
                if (shown) {
                    setClipboardOpen(false)
                    setEmojiOpen(false)
                }
                this@TactusIme.counter.row = if (shown) this.counter else null
            }
        }
        val keyboard = KeyboardView(this).apply {
            onKey = ::onKey
            onCursorMove = ::moveCursor
            onLanguageSwipe = ::switchLanguage
            touchModel = this@TactusIme.touchModel
        }
        val panel = ClipboardPanel(this).apply {
            visibility = View.GONE
            onPaste = ::pasteClip
            onRemove = { forgetClips(listOf(it)); show(clipHistory) }
            onClear = { forgetClips(clipHistory.toList()); show(clipHistory) }
        }
        val emoji = EmojiPanel(this).apply {
            visibility = View.GONE
            onPick = ::typeEmoji
            onBackspace = ::deleteBeforeCursor
            onClose = { setEmojiOpen(false) }
        }
        suggestionStrip = strip
        keyboardView = keyboard
        clipboardPanel = panel
        emojiPanel = emoji

        // The panel sits on top of the keys, which still set the height.
        val keys = KeysFrame(this).apply {
            clipChildren = false
            addView(keyboard, MATCH_PARENT, WRAP_CONTENT)
            addView(panel, MATCH_PARENT, MATCH_PARENT)
            addView(emoji, MATCH_PARENT, MATCH_PARENT)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.keyboard_bg))
            addView(strip, MATCH_PARENT, WRAP_CONTENT)
            addView(keys, MATCH_PARENT, WRAP_CONTENT)
            // The long-press options of a top-row key are drawn
            // over the suggestion strip.
            clipChildren = false
            // Since Android 15 the keyboard is drawn under the navigation bar.
            setOnApplyWindowInsetsListener { view, insets ->
                val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Ignoring visibility: while the foreground app hides the bar (full-screen
                    // viewer, immersive mode) the plain inset is 0, and the padding used to stay
                    // at 0 once the bar came back, leaving the buttons over the keys.
                    // The tappable element is the height of the buttons the system draws over
                    // the keyboard: with gestures it is taller than the navigation bar inset
                    // (45 vs 144 px on a Samsung), and the IME buttons covered the bottom row.
                    maxOf(
                        insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom,
                        insets.getInsets(WindowInsets.Type.tappableElement()).bottom,
                    )
                } else {
                    0
                }
                if (view.paddingBottom != bottom) {
                    view.setPadding(0, 0, 0, bottom)
                    // The window keeps the height it had with the old padding unless it is laid out again.
                    view.post {
                        window?.window?.setLayout(MATCH_PARENT, WRAP_CONTENT)
                        view.requestLayout()
                    }
                }
                insets
            }
            // A view set again with setInputView is not sent the insets by itself, and
            // without them it slides under the navigation bar.
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = view.requestApplyInsets()
                override fun onViewDetachedFromWindow(view: View) = Unit
            })
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // The language changed in the app since the keys were built.
        val current = AppLanguage.current(this)
        if (current != language) {
            language = current
            AppLanguage.applyTo(this)
            setInputView(onCreateInputView())
        }
        val predictions = wantsPredictions(info) && settings.suggestions
        engine.reset()
        touchModel.interrupt()
        engine.setShift(ShiftState.OFF)
        engine.setLanguage(settings.language)
        engine.setPredictionsEnabled(predictions)
        engine.setAutocorrectEnabled(settings.autocorrect)
        keyboardView?.applySettings(settings)
        keyboardView?.language = settings.language
        lastSpaceAt = 0L

        suggestionStrip?.predictionsEnabled = predictions
        suggestionStrip?.hasSelection = info.initialSelStart != info.initialSelEnd
        selectionEnd = info.initialSelEnd
        cursorBeforeSelectAll = null
        setClipboardOpen(false)
        setEmojiOpen(false)
        // Each field starts on the tools.
        suggestionStrip?.counterOpen = false
        suggestionStrip?.counterAvailable = settings.textCounter && !isPassword(info)
        clearedText = null
        paintNavigationBar()
        window?.window?.decorView?.requestApplyInsets()
        keyboardView?.parent?.let { (it as? View)?.requestApplyInsets() }
        keyboardView?.enterAction = enterAction(info)
        keyboardView?.layout = when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME -> Layouts.symbols
            else -> Layouts.letters(settings.language, settings.emojis)
        }
        updateAutoCaps()
        refreshViews()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        currentInputConnection?.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        saveLearning()
        suggestionStrip?.counterOpen = false
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        suggestionStrip?.hasSelection = newSelStart != newSelEnd
        selectionEnd = newSelEnd
        if (newSelStart == newSelEnd) cursorBeforeSelectAll = null
        // If the user moved the cursor out of the composing word, it is committed as is.
        val composing = candidatesStart >= 0
        if (composing && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            currentInputConnection?.finishComposingText()
            engine.reset()
            touchModel.interrupt()
            refreshViews()
        }
        counter.refresh()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        counter.trimMemory()
    }

    private fun onKey(key: KeyDef, alternatives: List<KeyAlternative>) {
        keysSinceSave++
        clearedText = null
        val spaceBefore = lastSpaceAt
        lastSpaceAt = 0L
        when (val code = key.code) {
            is KeyCode.Text -> {
                applyActions(engine.press(Key.Text(code.value, alternatives)))
                forgetCorrectedTaps()
            }
            KeyCode.Shift -> applyActions(engine.press(Key.Shift))
            KeyCode.Backspace -> applyActions(engine.press(Key.Backspace))
            KeyCode.Space -> {
                val now = SystemClock.uptimeMillis()
                if (settings.doubleSpacePeriod && now - spaceBefore < DOUBLE_SPACE_MS && periodInsteadOfSpace()) {
                    touchModel.interrupt()
                } else {
                    applyActions(engine.press(Key.Space))
                    forgetCorrectedTaps()
                    lastSpaceAt = now
                }
                updateAutoCaps()
            }
            KeyCode.Enter -> {
                applyActions(engine.press(Key.Enter))
                updateAutoCaps()
            }
            KeyCode.ToSymbols -> keyboardView?.layout = Layouts.symbols
            KeyCode.ToMoreSymbols -> keyboardView?.layout = Layouts.moreSymbols
            KeyCode.ToLetters -> keyboardView?.layout = Layouts.letters(settings.language, settings.emojis)
            KeyCode.Emoji -> setEmojiOpen(true)
        }
        // The keyboard can stay open for hours without hiding, and if the system kills the
        // process what was learned is lost: it is also saved every so many keys.
        if (keysSinceSave >= SAVE_EVERY_KEYS && (key.code == KeyCode.Space || key.code == KeyCode.Enter)) {
            saveLearning()
        }
        refreshViews()
    }

    private fun periodInsteadOfSpace(): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: return false
        if (before.length != 2 || before[1] != ' ' || !before[0].isLetterOrDigit()) return false
        engine.reset()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(1, 0)
        ic.commitText(". ", 1)
        ic.endBatchEdit()
        return true
    }

    // The keys of an autocorrected word were not the intended ones: the touch model
    // must not learn them. The last pending tap is the space or the sign.
    private fun forgetCorrectedTaps() {
        val correction = engine.lastCorrection() ?: return
        val letters = correction.original.codePointCount(0, correction.original.length)
        touchModel.discardRecent(letters.toUInt(), 1u)
    }

    private fun onTool(tool: Tool) {
        val ic = currentInputConnection ?: return
        // Tools act on text already written: a half-typed word is committed as is.
        ic.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        val cleared = clearedText
        if (tool != Tool.UNDO) clearedText = null
        if (tool != Tool.CANCEL_SELECTION && tool != Tool.COPY) cursorBeforeSelectAll = null
        when (tool) {
            Tool.SETTINGS -> openSettings()
            Tool.CLIPBOARD -> setClipboardOpen(clipboardPanel?.visibility != View.VISIBLE)
            Tool.UNDO -> if (cleared != null) {
                ic.commitText(cleared, 1)
                clearedText = null
            } else {
                sendShortcut(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            }
            Tool.REDO -> sendShortcut(
                KeyEvent.KEYCODE_Z,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON,
            )
            Tool.SELECT_ALL -> {
                cursorBeforeSelectAll = selectionEnd
                ic.performContextMenuAction(android.R.id.selectAll)
            }
            Tool.CANCEL_SELECTION -> {
                val cursor = cursorBeforeSelectAll ?: selectionEnd
                ic.setSelection(cursor, cursor)
            }
            Tool.CURSOR_LEFT -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT)
            Tool.CURSOR_RIGHT -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_RIGHT)
            Tool.COPY -> ic.performContextMenuAction(android.R.id.copy)
            Tool.CUT -> ic.performContextMenuAction(android.R.id.cut)
            Tool.CLEAR_ALL -> clearAll()
        }
        recomputeAutoCaps()
        refreshViews()
    }

    private fun openSettings() {
        requestHideSelf(0)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun clearAll() {
        val ic = currentInputConnection ?: return
        val text = ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
            ?: (ic.getTextBeforeCursor(MAX_FIELD_TEXT, 0)?.toString().orEmpty() +
                ic.getSelectedText(0)?.toString().orEmpty() +
                ic.getTextAfterCursor(MAX_FIELD_TEXT, 0)?.toString().orEmpty())
        if (text.isEmpty()) return
        ic.beginBatchEdit()
        ic.performContextMenuAction(android.R.id.selectAll)
        ic.commitText("", 1)
        ic.endBatchEdit()
        clearedText = text
    }

    /** Ctrl+Z and Ctrl+Shift+Z: Android text fields and browsers understand them. */
    private fun sendShortcut(keyCode: Int, meta: Int) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    private fun setEmojiOpen(open: Boolean) {
        val panel = emojiPanel ?: return
        if (open) {
            setClipboardOpen(false)
            panel.open()
        }
        panel.visibility = if (open) View.VISIBLE else View.GONE
    }

    private fun typeEmoji(emoji: String) {
        val ic = currentInputConnection ?: return
        ic.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        ic.commitText(emoji, 1)
        recomputeAutoCaps()
        refreshViews()
    }

    /** Deletes by the field's own rules, so an emoji that is several characters goes in one. */
    private fun deleteBeforeCursor() {
        val ic = currentInputConnection ?: return
        ic.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        recomputeAutoCaps()
        refreshViews()
    }

    private fun setClipboardOpen(open: Boolean) {
        val panel = clipboardPanel ?: return
        if (open) {
            setEmojiOpen(false)
            rememberClip()
            panel.show(clipHistory)
        }
        panel.visibility = if (open) View.VISIBLE else View.GONE
        suggestionStrip?.clipboardOpen = open
    }

    private fun moveCursor(steps: Int) {
        val ic = currentInputConnection ?: return
        ic.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        val key = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(key) }
        recomputeAutoCaps()
        refreshViews()
    }

    private fun pasteClip(clip: Clip) {
        val ic = currentInputConnection ?: return
        ic.finishComposingText()
        engine.reset()
        touchModel.interrupt()
        when (clip) {
            is Clip.Text -> ic.commitText(clip.text, 1)
            is Clip.Image -> pasteImage(ic, clip)
        }
        recomputeAutoCaps()
        refreshViews()
    }

    /** An image goes in only if the field says it takes that type (messaging apps, notes…). */
    private fun pasteImage(ic: InputConnection, clip: Clip.Image) {
        val accepted = currentInputEditorInfo?.contentMimeTypes.orEmpty()
            .any { ClipDescription.compareMimeTypes(clip.mime, it) }
        val description = ClipDescription(getString(R.string.clipboard_image), arrayOf(clip.mime))
        val content = InputContentInfo(ClipImages.uri(this, clip.file), description)
        if (!accepted || !ic.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)) {
            Toast.makeText(this, R.string.clipboard_image_refused, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Removes from the history. If what is removed is what is on the Android clipboard now, it
     * is deleted from there too: otherwise it would come back as soon as Android closed the keyboard
     * to free memory, or when the system puts the same text back, which some phones do.
     */
    private fun forgetClips(clips: List<Clip>) {
        val keys = clips.map { it.key }.toSet()
        dismissedClips += keys
        clipHistory.removeAll(clips.toSet())
        clips.filterIsInstance<Clip.Image>().forEach(ClipImages::delete)
        val current = try {
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.let { item ->
                item.uri?.toString() ?: item.coerceToText(this)?.toString()
            }
        } catch (e: SecurityException) {
            null
        }
        if (current != null && current in keys) {
            try {
                clipboard?.clearPrimaryClip()
            } catch (e: SecurityException) {
                // No clipboard access: at least it stays out of the history.
            }
        }
    }

    private fun rememberClip(copied: Boolean = false) {
        val clip = clipboard?.primaryClip ?: return
        if (clip.itemCount == 0) return
        // Passwords and codes the app marked as private are not stored.
        val sensitive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        if (sensitive) return
        val item = clip.getItemAt(0)
        val imageType = (0 until clip.description.mimeTypeCount).map(clip.description::getMimeType)
            .firstOrNull { it.startsWith("image/") }
        val uri = item.uri
        if (imageType != null && uri != null) {
            rememberImage(uri, imageType, copied)
            return
        }
        val text = item.coerceToText(this)?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (copied) dismissedClips -= text else if (text in dismissedClips) return
        addToHistory(Clip.Text(text))
    }

    private fun rememberImage(uri: Uri, mime: String, copied: Boolean) {
        val key = uri.toString()
        if (copied) dismissedClips -= key else if (key in dismissedClips) return
        // Already there (the panel was opened again): nothing to copy.
        clipHistory.firstOrNull { it.key == key }?.let { addToHistory(it); return }
        try {
            imageWorker.execute {
                val image = ClipImages.save(this, uri, mime) ?: return@execute
                Handler(Looper.getMainLooper()).post { addToHistory(image) }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // The keyboard is closing.
        }
    }

    private fun addToHistory(clip: Clip) {
        // The same picture copied from somewhere else is the same file.
        clipHistory.removeAll { it == clip || (it is Clip.Image && clip is Clip.Image && it.file == clip.file) }
        clipHistory.addFirst(clip)
        while (clipHistory.size > MAX_CLIPS) {
            (clipHistory.removeLast() as? Clip.Image)?.let(ClipImages::delete)
        }
        clipboardPanel?.takeIf { it.visibility == View.VISIBLE }?.show(clipHistory)
    }

    /**
     * The navigation bar in the same colour as the keyboard. Since Android 15 the window
     * is drawn under it and the bottom padding is enough; before, it has to be painted, and in
     * both cases the scrim the system adds for contrast has to be removed.
     */
    @Suppress("DEPRECATION")
    private fun paintNavigationBar() {
        val w = window?.window ?: return
        val color = getColor(R.color.keyboard_bg)
        val light = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        w.navigationBarColor = color
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) w.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            w.insetsController?.setSystemBarsAppearance(
                if (light) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else if (light) {
            w.decorView.systemUiVisibility = w.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun onSuggestionPicked(word: String) {
        touchModel.interrupt()
        applyActions(engine.pickSuggestion(word))
        refreshViews()
    }

    private fun applyActions(actions: List<EditAction>) {
        if (actions.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        for (action in actions) {
            when (action) {
                is EditAction.Compose -> ic.setComposingText(action.text, 1)
                is EditAction.Commit -> ic.commitText(action.text, 1)
                EditAction.DeleteBackward -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                is EditAction.DeleteBefore -> ic.deleteSurroundingText(action.count.toInt(), 0)
                EditAction.Enter -> performEnter()
            }
        }
        ic.endBatchEdit()
    }

    private fun performEnter() {
        val action = enterAction(currentInputEditorInfo)
        if (action != EditorInfo.IME_ACTION_NONE) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendKeyChar('\n')
        }
    }

    /** The action Enter runs in this field, or IME_ACTION_NONE if it inserts a line break. */
    private fun enterAction(info: EditorInfo): Int {
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        return if (noEnterAction || action == EditorInfo.IME_ACTION_UNSPECIFIED) EditorInfo.IME_ACTION_NONE else action
    }

    /** After moving the cursor or changing the text without typing: the previous auto-capital no longer applies. */
    private fun recomputeAutoCaps() {
        if (engine.shiftState() == ShiftState.ONCE) engine.setShift(ShiftState.OFF)
        updateAutoCaps()
    }

    private fun updateAutoCaps() {
        if (!settings.autoCaps) return
        val ic = currentInputConnection ?: return
        val capsNeeded = ic.getCursorCapsMode(currentInputEditorInfo.inputType) != 0
        if (capsNeeded && engine.shiftState() == ShiftState.OFF) engine.setShift(ShiftState.ONCE)
    }

    /** Español ⇄ English, from a swipe over the space bar. It is kept as the setting. */
    private fun switchLanguage() {
        // The word being typed stays as it is.
        currentInputConnection?.finishComposingText()
        val language = if (settings.language == Language.ENGLISH) Language.SPANISH else Language.ENGLISH
        settings.language = language
        engine.setLanguage(language)
        keyboardView?.let {
            it.language = language
            if (Layouts.isLetters(it.layout)) it.layout = Layouts.letters(language, settings.emojis)
        }
        refreshViews()
    }

    private fun refreshViews() {
        keyboardView?.shiftState = engine.shiftState()
        val suggestions = engine.suggestions(SUGGESTION_COUNT)
        suggestionStrip?.show(suggestions.words, suggestions.autocorrect)
        counter.refresh()
    }

    private fun saveLearning() {
        keysSinceSave = 0
        prefs().edit()
            .putString(PREF_TOUCH_MODEL, touchModel.exportState())
            .putString(PREF_USER_WORDS, engine.exportUserWords())
            .apply()
    }

    /** A password is never read to be counted. */
    private fun isPassword(info: EditorInfo): Boolean {
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun wantsPredictions(info: EditorInfo): Boolean {
        val type = info.inputType
        if ((type and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        if ((type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) return false
        return (type and InputType.TYPE_MASK_VARIATION) !in NO_PREDICTION_VARIATIONS
    }

    companion object {
        private const val SUGGESTION_COUNT = 3u
        private const val SAVE_EVERY_KEYS = 50
        private const val MAX_CLIPS = 30
        private const val MAX_FIELD_TEXT = 100_000
        const val PREF_TOUCH_MODEL = "touch_model"
        const val PREF_USER_WORDS = "user_words"
        private const val DOUBLE_SPACE_MS = 1000L

        private val NO_PREDICTION_VARIATIONS = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )
    }
}

/**
 * The keys set the height; the panels that take their place (clipboard, emoji) are given
 * exactly that, so a long list inside one cannot make the whole keyboard taller.
 */
private class KeysFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val keys = getChildAt(0)
        measureChild(keys, widthMeasureSpec, heightMeasureSpec)
        val width = keys.measuredWidth
        val height = keys.measuredHeight
        for (i in 1 until childCount) {
            getChildAt(i).measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, height)
    }
}

internal fun Context.prefs(): SharedPreferences = getSharedPreferences("tactus", Context.MODE_PRIVATE)
