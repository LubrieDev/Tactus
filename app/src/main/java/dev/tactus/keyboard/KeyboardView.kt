package dev.tactus.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import dev.tactus.core.KeyAlternative
import dev.tactus.core.KeyRect
import dev.tactus.core.Language
import dev.tactus.core.ShiftState
import dev.tactus.core.TouchModel

@SuppressLint("ViewConstructor")
class KeyboardView(context: Context) : View(context) {

    /** For letters, the keys the user may have meant; empty for the rest. */
    var onKey: ((KeyDef, List<KeyAlternative>) -> Unit)? = null

    /** Dragging over the space bar moves the cursor: steps of one character, signed. */
    var onCursorMove: ((Int) -> Unit)? = null

    /** A quick swipe over the space bar: switch the typing language. */
    var onLanguageSwipe: (() -> Unit)? = null

    /** The typing language, shown on the space bar. */
    var language: Language = Language.SPANISH
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var layout: KeyboardLayout = Layouts.lettersSpanish
        set(value) {
            if (field === value) return
            field = value
            placeKeys()
            requestLayout()
            invalidate()
        }

    var touchModel: TouchModel? = null
        set(value) {
            field = value
            placeKeys()
        }

    var shiftState: ShiftState = ShiftState.OFF
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private class PlacedKey(val index: Int, val def: KeyDef, val rect: RectF, val hitRect: RectF)

    /** The long-press options of a key, drawn above it. */
    private class Popup(val options: List<String>, val rects: List<RectF>, val frame: RectF) {
        var selected = 0
    }

    private var keys: List<PlacedKey> = emptyList()
    private var pressed: PlacedKey? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var pressedX = 0f
    private var pressedY = 0f
    private var popup: Popup? = null
    private var cursorDrag = false
    private var languageSwipe = false
    private var dragAnchorX = 0f

    // Proportions measured on Google's keyboard: 46 dp rows, more vertical than horizontal
    // gap. With 54 dp the top row was far away and was pressed low.
    private var rowHeight = context.dp(Settings.KeyHeight.NORMAL.dp)
    private var longPressMs = Settings.LongPress.NORMAL.ms
    private var signatureKey = true
    private var vibration = true
    private var sound = false
    private val audio = context.getSystemService(AudioManager::class.java)
    private val gap = context.dp(5f)
    private val verticalGap = context.dp(8f)
    // How far a quick swipe over the space bar must go to switch the language.
    private val swipeStart = context.dp(24f)
    private val dragStep = context.dp(6f)
    // How far the finger must move to change key while resting (the AOSP
    // keyboard's value): avoids jumps from finger tremor right on the border.
    private val hysteresis = context.dp(8f)
    // Ordo design system: radius 8 on controls and 12 on what floats, 1 px lines
    // instead of shadows, Fluvent Sans 400/500 and a single accent for what is active.
    private val corner = context.dp(8f)
    private val popupCorner = context.dp(12f)
    private val hairline = context.dp(1f)
    private val iconHeight = context.dp(22f)
    private val letterTextSize = context.sp(22f)
    private val labelTextSize = context.sp(15f)
    private val hintTextSize = context.sp(9f)

    private val backgroundPaint = Paint().apply { color = context.getColor(R.color.keyboard_bg) }
    private val keyColor = context.getColor(R.color.key_bg)
    private val functionKeyColor = context.getColor(R.color.key_mod_bg)
    private val borderColor = context.getColor(R.color.key_border)
    private val pressedOverlay = context.getColor(R.color.key_pressed_overlay)
    private val primaryColor = context.getColor(R.color.primary_bg)
    private val primaryTextColor = context.getColor(R.color.primary_text)
    private val accentColor = context.getColor(R.color.key_accent)
    private val accentTint = context.getColor(R.color.accent_tint)
    private val accentTextColor = context.getColor(R.color.accent_text)
    private val onAccentColor = context.getColor(R.color.key_accent_text)
    private val textColor = context.getColor(R.color.key_text)
    private val dimTextColor = context.getColor(R.color.text_dim)
    private val popupColor = context.getColor(R.color.popup_bg)
    private val popupBorderColor = context.getColor(R.color.popup_border)
    private val hintColor = context.getColor(R.color.key_hint)

    private val sansRegular = context.resources.getFont(R.font.fluvent_sans_regular)
    private val sansMedium = context.resources.getFont(R.font.fluvent_sans_medium)
    // The typeface of the keys: Fluvent Sans, or the one the user picked (one weight for both).
    private var regular = sansRegular
    private var medium = sansMedium

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = hairline
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    // The only thing that floats: a menu shadow (level 1) besides its line.
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        setShadowLayer(context.dp(8f), 0f, context.dp(2f), if (dark) 0x40000000 else 0x14000000)
    }
    private val icons = HashMap<Int, Drawable>()
    private val scratch = RectF()

    /** The field's action (EditorInfo.IME_ACTION_*), which decides the Enter icon. */
    var enterAction: Int = EditorInfo.IME_ACTION_NONE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val layerName
        get() = when {
            // The Spanish one keeps the name from before English, and with it what was learned.
            Layouts.isSpanishLetters(layout) -> "letters"
            Layouts.isEnglishLetters(layout) -> "letters_en"
            layout === Layouts.moreSymbols -> "more_symbols"
            else -> "symbols"
        }

    private val repeatBackspace = object : Runnable {
        override fun run() {
            val key = pressed ?: return
            touchModel?.recordBackspace()
            onKey?.invoke(key.def, emptyList())
            postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    // Holding the space bar enters cursor mode, even if the finger has not moved yet; a
    // quick swipe without holding switches the language instead.
    fun applySettings(settings: Settings) {
        val glyphs = GlyphFonts.resolve(context, settings)
        if ((glyphs ?: sansRegular) !== regular) {
            regular = glyphs ?: sansRegular
            medium = glyphs ?: sansMedium
            invalidate()
        }
        val height = context.dp(settings.keyHeight.dp)
        longPressMs = settings.longPress.ms
        vibration = settings.vibration
        sound = settings.sound
        if (signatureKey != settings.signatureKey) {
            signatureKey = settings.signatureKey
            invalidate()
        }
        if (height != rowHeight) {
            rowHeight = height
            placeKeys()
            requestLayout()
            invalidate()
        }
    }

    private fun haptic(type: Int) {
        if (vibration) performHapticFeedback(type)
    }

    private fun soundFor(code: KeyCode) = when (code) {
        KeyCode.Backspace -> AudioManager.FX_KEYPRESS_DELETE
        KeyCode.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
        KeyCode.Enter -> AudioManager.FX_KEYPRESS_RETURN
        else -> AudioManager.FX_KEYPRESS_STANDARD
    }

    private val startCursorDrag = Runnable {
        if (pressed?.def?.code == KeyCode.Space) beginCursorDrag(pressedX)
    }

    private fun beginCursorDrag(x: Float) {
        removeCallbacks(startCursorDrag)
        cursorDrag = true
        dragAnchorX = x
        haptic(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private val openPopup = Runnable {
        val key = pressed ?: return@Runnable
        popup = buildPopup(key)
        haptic(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = rowHeight * layout.size + verticalGap + paddingTop + paddingBottom
        setMeasuredDimension(width, height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = placeKeys()

    private fun placeKeys() {
        if (width == 0) return
        val maxRowWeight = layout.maxOf { row -> row.sumOf { it.weight.toDouble() } }.toFloat()
        val unit = width / maxRowWeight

        var index = 0
        keys = layout.flatMapIndexed { rowIndex, row ->
            val rowWidth = row.sumOf { it.weight.toDouble() }.toFloat() * unit
            val top = paddingTop + verticalGap / 2 + rowIndex * rowHeight
            var x = (width - rowWidth) / 2

            row.map { def ->
                val w = def.weight * unit
                // The touch area also covers the gap between keys.
                val hit = RectF(x, top, x + w, top + rowHeight)
                val rect = RectF(
                    hit.left + gap / 2, hit.top + verticalGap / 2, hit.right - gap / 2, hit.bottom - verticalGap / 2,
                )
                x += w
                PlacedKey(index++, def, rect, hit)
            }
        }
        touchModel?.setLayout(layerName, keys.map { k ->
            KeyRect(k.def.id, k.hitRect.left, k.hitRect.top, k.hitRect.right, k.hitRect.bottom)
        })
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        for (key in keys) drawKey(canvas, key)
        popup?.let { drawPopup(canvas, it) }
    }

    private fun drawKey(canvas: Canvas, key: PlacedKey) {
        val code = key.def.code
        val isEnter = code == KeyCode.Enter
        val shiftLocked = code == KeyCode.Shift && shiftState == ShiftState.LOCKED
        // The signature key, filled with the accent like the key in the app icon.
        val signature = signatureKey && code == KeyCode.Text(SIGNATURE_KEY)

        // Enter is the main action: high-contrast neutral, not the accent.
        keyPaint.color = when {
            isEnter -> primaryColor
            signature -> accentColor
            key.def.isFunction -> functionKeyColor
            else -> keyColor
        }
        canvas.drawRoundRect(key.rect, corner, corner, keyPaint)
        if (shiftLocked) {
            keyPaint.color = accentTint
            canvas.drawRoundRect(key.rect, corner, corner, keyPaint)
        }
        if (!isEnter && !signature) {
            borderPaint.color = borderColor
            scratch.set(key.rect)
            scratch.inset(hairline / 2, hairline / 2)
            canvas.drawRoundRect(scratch, corner, corner, borderPaint)
        }
        if (key === pressed) {
            keyPaint.color = when {
                isEnter -> (primaryTextColor and 0x00FFFFFF) or 0x30000000
                signature -> (onAccentColor and 0x00FFFFFF) or 0x30000000
                else -> pressedOverlay
            }
            canvas.drawRoundRect(key.rect, corner, corner, keyPaint)
        }

        if (code == KeyCode.Space) {
            textPaint.typeface = regular
            textPaint.textSize = labelTextSize
            textPaint.color = dimTextColor
            drawCentered(canvas, spaceLabel, key.rect)
            return
        }

        val icon = iconFor(code)
        if (icon != null) {
            val tint = when {
                isEnter -> primaryTextColor
                code == KeyCode.Shift && shiftState != ShiftState.OFF -> accentTextColor
                else -> textColor
            }
            drawIcon(canvas, icon, key.rect, tint)
            return
        }

        val label = if (code is KeyCode.Text) caseFor(key.def.label) else key.def.label
        val single = label.length == 1
        textPaint.typeface = if (single) regular else medium
        textPaint.textSize = if (single) letterTextSize else labelTextSize
        textPaint.color = if (signature) onAccentColor else textColor
        drawCentered(canvas, label, key.rect)

        key.def.more.firstOrNull()?.let { hint ->
            textPaint.typeface = regular
            textPaint.textSize = hintTextSize
            textPaint.color = hintColor
            // In the corner, always lowercase: in uppercase the accent collided with the letter.
            val inset = context.dp(3f)
            canvas.drawText(
                hint, key.rect.right - inset - textPaint.measureText(hint) / 2,
                key.rect.top + inset + hintTextSize * 0.75f, textPaint,
            )
        }
    }

    private fun iconFor(code: KeyCode): Int? = when (code) {
        KeyCode.Backspace -> R.drawable.ic_key_backspace
        KeyCode.Emoji -> R.drawable.ic_key_emoji
        KeyCode.Shift -> when (shiftState) {
            ShiftState.OFF -> R.drawable.ic_key_shift
            ShiftState.ONCE -> R.drawable.ic_key_shift_on
            ShiftState.LOCKED -> R.drawable.ic_key_caps_lock
        }
        KeyCode.Enter -> when (enterAction) {
            EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_key_search
            EditorInfo.IME_ACTION_SEND -> R.drawable.ic_key_send
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_key_go
            EditorInfo.IME_ACTION_DONE -> R.drawable.ic_key_done
            else -> R.drawable.ic_key_enter
        }
        else -> null
    }

    private fun drawIcon(canvas: Canvas, id: Int, rect: RectF, tint: Int) {
        val icon = icons.getOrPut(id) { context.getDrawable(id)!!.mutate() }
        val h = iconHeight
        val w = h * icon.intrinsicWidth / icon.intrinsicHeight
        val left = (rect.centerX() - w / 2).toInt()
        val top = (rect.centerY() - h / 2).toInt()
        icon.setBounds(left, top, left + w.toInt(), top + h.toInt())
        icon.setTint(tint)
        icon.draw(canvas)
    }

    private fun drawCentered(canvas: Canvas, text: String, rect: RectF) {
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, rect.centerX(), baseline, textPaint)
    }

    private fun drawPopup(canvas: Canvas, popup: Popup) {
        popupPaint.color = popupColor
        canvas.drawRoundRect(popup.frame, popupCorner, popupCorner, popupPaint)
        borderPaint.color = popupBorderColor
        scratch.set(popup.frame)
        scratch.inset(hairline / 2, hairline / 2)
        canvas.drawRoundRect(scratch, popupCorner, popupCorner, borderPaint)
        textPaint.typeface = regular
        textPaint.textSize = letterTextSize
        popup.options.forEachIndexed { i, option ->
            val rect = popup.rects[i]
            if (i == popup.selected) {
                keyPaint.color = accentColor
                canvas.drawRoundRect(rect, corner, corner, keyPaint)
            }
            textPaint.color = if (i == popup.selected) onAccentColor else textColor
            drawCentered(canvas, caseFor(option), rect)
        }
    }

    /**
     * A row of options right above the key. The first sits over the finger and the rest
     * extends towards the side with more room; what does not fit there continues on the
     * other side, so the first one does not move away from the finger. Over the top row it leaves the view and
     * covers the suggestion strip (the container does not clip its children).
     */
    private fun buildPopup(key: PlacedKey): Popup {
        val w = key.hitRect.width()
        val h = key.rect.height()
        val towardsLeft = key.hitRect.centerX() > width / 2f
        val bottom = key.rect.top - verticalGap
        val space = if (towardsLeft) key.hitRect.right else width - key.hitRect.left
        // The 0.01 absorbs float rounding when the keys fit exactly.
        val room = (space / w + 0.01f).toInt()
        val direction = if (towardsLeft) -1 else 1
        val rects = key.def.more.indices.map { i ->
            val slot = if (i < room) i else room - i - 1
            val left = key.hitRect.left + direction * slot * w
            RectF(left, bottom - h, left + w, bottom)
        }
        val frame = RectF(rects.minOf { it.left }, bottom - h, rects.maxOf { it.right }, bottom)
        val shift = when {
            frame.left < 0f -> -frame.left
            frame.right > width -> width - frame.right
            else -> 0f
        }
        rects.forEach { it.offset(shift, 0f) }
        frame.offset(shift, 0f)
        val pad = popupCorner - corner
        rects.forEach { it.inset(pad, pad) }
        return Popup(key.def.more, rects, frame)
    }

    private val spaceLabel
        get() = context.getString(if (language == Language.ENGLISH) R.string.language_english else R.string.language_spanish)

    private fun caseFor(text: String) = if (shiftState == ShiftState.OFF) text else text.uppercase()

    // A key is typed when the finger lifts (or when another finger lands, for fast
    // two-thumb typing). Backspace acts when the finger goes down and repeats.

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> press(event, 0)
            MotionEvent.ACTION_POINTER_DOWN -> {
                release(commit = true)
                press(event, event.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index >= 0 && pressed?.def?.code == KeyCode.Space) {
                    val x = event.getX(index)
                    if (cursorDrag) {
                        val steps = ((x - dragAnchorX) / dragStep).toInt()
                        if (steps != 0) {
                            dragAnchorX += steps * dragStep
                            onCursorMove?.invoke(steps)
                            haptic(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        return true
                    }
                    if (!languageSwipe && kotlin.math.abs(x - pressedX) > swipeStart) {
                        // Swiping before the hold: it will not become cursor mode.
                        languageSwipe = true
                        removeCallbacks(startCursorDrag)
                    }
                    if (languageSwipe) return true
                }
                val open = popup
                if (open != null && index >= 0) {
                    val x = event.getX(index)
                    val nearest = open.rects.indices.minBy { kotlin.math.abs(open.rects[it].centerX() - x) }
                    if (nearest != open.selected) {
                        open.selected = nearest
                        invalidate()
                    }
                    return true
                }
                val moved = index >= 0 &&
                    Math.hypot((event.getX(index) - pressedX).toDouble(), (event.getY(index) - pressedY).toDouble()) > hysteresis
                if (moved) {
                    val key = keyAt(event.getX(index), event.getY(index))
                    if (key !== pressed) {
                        removeCallbacks(repeatBackspace)
                        removeCallbacks(openPopup)
                        if (key != null && key.def.more.isNotEmpty()) postDelayed(openPopup, longPressMs)
                        pressed = key
                        pressedX = event.getX(index)
                        pressedY = event.getY(index)
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    release(commit = true)
                }
            MotionEvent.ACTION_UP -> release(commit = true)
            MotionEvent.ACTION_CANCEL -> release(commit = false)
        }
        return true
    }

    private fun press(event: MotionEvent, pointerIndex: Int) {
        activePointerId = event.getPointerId(pointerIndex)
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val key = keyAt(x, y)
        pressedX = x
        pressedY = y
        if (key == null) return
        pressed = key
        haptic(HapticFeedbackConstants.KEYBOARD_TAP)
        if (sound) audio?.playSoundEffect(soundFor(key.def.code), -1f)
        if (key.def.more.isNotEmpty()) postDelayed(openPopup, longPressMs)
        if (key.def.code == KeyCode.Space) postDelayed(startCursorDrag, longPressMs)
        if (key.def.code == KeyCode.Backspace) {
            touchModel?.recordBackspace()
            onKey?.invoke(key.def, emptyList())
            postDelayed(repeatBackspace, REPEAT_DELAY_MS)
        }
        invalidate()
    }

    private fun release(commit: Boolean) {
        removeCallbacks(repeatBackspace)
        removeCallbacks(openPopup)
        removeCallbacks(startCursorDrag)
        val key = pressed
        val open = popup
        val dragged = cursorDrag
        val swiped = languageSwipe
        popup = null
        cursorDrag = false
        languageSwipe = false
        pressed = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (dragged) {
            // The space was used to move the cursor: it is not typed.
        } else if (swiped) {
            if (commit) {
                touchModel?.interrupt()
                haptic(HapticFeedbackConstants.LONG_PRESS)
                onLanguageSwipe?.invoke()
            }
        } else if (open != null) {
            if (commit) {
                // Not a tap at its key's position: the model must not learn it.
                touchModel?.interrupt()
                val option = open.options[open.selected]
                onKey?.invoke(KeyDef(KeyCode.Text(option), option), emptyList())
            }
        } else if (commit && key != null && key.def.code != KeyCode.Backspace) {
            if (key.def.writes) touchModel?.recordTap(key.index.toUInt(), pressedX, pressedY)
            val alternatives = if (key.def.code is KeyCode.Text) {
                touchModel?.alternatives(pressedX, pressedY).orEmpty()
            } else {
                emptyList()
            }
            onKey?.invoke(key.def, alternatives)
        }
        invalidate()
    }

    private fun keyAt(x: Float, y: Float): PlacedKey? {
        val model = touchModel ?: return keys.firstOrNull { it.hitRect.contains(x, y) }
        return model.resolve(x, y)?.let { keys.getOrNull(it.toInt()) }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(repeatBackspace)
        removeCallbacks(openPopup)
        removeCallbacks(startCursorDrag)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L
        const val SIGNATURE_KEY = "l"
    }
}
