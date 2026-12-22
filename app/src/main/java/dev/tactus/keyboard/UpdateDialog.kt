package dev.tactus.keyboard

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.text.format.Formatter
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * “Update now”: downloads the new version with its progress, checks it and hands it to the
 * Android installer, which asks for confirmation. An Ordo modal: radius 14, 1 px line.
 */
class UpdateDialog(private val activity: Activity, private val update: Updater.Update) {

    private val apk = checkNotNull(update.apk)
    private val dialog = Dialog(activity)
    private val cancel = AtomicBoolean(false)
    private var file: File? = null
    private var waitingPermission = false

    private val title = text(activity.getString(R.string.update_title, update.version), 17f, R.color.key_text, R.font.fluvent_serif_medium)
    private val body = text(activity.getString(R.string.update_downloading, apk.name), 14f, R.color.text_dim)
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(activity.getColor(R.color.key_accent))
        progressBackgroundTintList = ColorStateList.valueOf(activity.getColor(R.color.field_bg))
    }
    private val amount = text("", 13f, R.color.text_dim).apply { fontFeatureSettings = "tnum" }
    private val secondary = button(R.style.Tactus_Button)
    private val primary = button(R.style.Tactus_Button_Primary)

    fun show() {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = px(20f)
            setPadding(pad, pad, pad, px(16f))
            background = roundRect(activity, R.color.card_bg, 14f, R.color.key_border)
            addView(title)
            addView(body, block(top = 6f))
            addView(bar, block(top = 16f))
            addView(amount, block(top = 6f))
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.END
                    addView(secondary, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)))
                    addView(primary, LinearLayout.LayoutParams(WRAP_CONTENT, px(40f)).apply { marginStart = px(8f) })
                },
                block(top = 20f),
            )
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { cancel.set(true) }
        dialog.setOnDismissListener {
            cancel.set(true)
            Updater.onResult = null
        }
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val width = minOf(activity.resources.displayMetrics.widthPixels - px(48f), px(400f))
            setLayout(width, WRAP_CONTENT)
        }
        actions(secondary = R.string.update_cancel to { dialog.cancel() })
        dialog.show()
        // On returning from the Android settings with the permission granted, the install continues by itself.
        dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { focused ->
            if (focused && waitingPermission && activity.packageManager.canRequestPackageInstalls()) {
                waitingPermission = false
                install()
            }
        }
        download()
    }

    private fun download() {
        thread(name = "tactus-update") {
            val result = try {
                Result.success(
                    Updater.download(activity, apk, cancel) { got, total ->
                        activity.runOnUiThread { showProgress(got, total) }
                    },
                )
            } catch (e: IOException) {
                Result.failure(e)
            }
            activity.runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                result.fold(
                    onSuccess = { file = it; install() },
                    onFailure = { fail(activity.getString(R.string.update_failed_download, reason(it))) },
                )
            }
        }
    }

    private fun showProgress(got: Long, total: Long) {
        if (total <= 0) return
        bar.progress = (got * 1000 / total).toInt()
        amount.text = activity.getString(
            R.string.update_progress,
            (got * 100 / total).toInt(),
            Formatter.formatShortFileSize(activity, got),
            Formatter.formatShortFileSize(activity, total),
        )
    }

    private fun install() {
        val file = file ?: return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            askPermission()
            return
        }
        bar.visibility = View.VISIBLE
        body.setTextColor(activity.getColor(R.color.text_dim))
        bar.isIndeterminate = true
        amount.visibility = View.GONE
        body.setText(R.string.update_installing)
        actions(secondary = R.string.update_close to { dialog.dismiss() })
        Updater.onResult = { error ->
            if (error == null) {
                dialog.dismiss()
            } else {
                fail(activity.getString(R.string.update_failed_install, error), retry = true)
            }
        }
        try {
            Updater.verify(activity, file)
            Updater.install(activity, file)
        } catch (e: Exception) {
            fail(activity.getString(R.string.update_failed_install, reason(e)), retry = e !is Updater.Failure)
        }
    }

    /**
     * The first time, Android has to allow Tactus to install apps. If the installer itself
     * asked, it would cancel this install when the permission is granted: it is asked first.
     */
    private fun askPermission() {
        waitingPermission = true
        bar.visibility = View.GONE
        amount.visibility = View.GONE
        body.setText(R.string.update_permission)
        actions(
            secondary = R.string.update_cancel to { dialog.dismiss() },
            primary = R.string.update_allow to {
                activity.startActivity(
                    Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                )
            },
        )
    }

    /** An error, with Close and the release page; if possible, also Try again. */
    private fun fail(message: String, retry: Boolean = false) {
        bar.visibility = View.GONE
        amount.visibility = View.GONE
        body.text = message
        body.setTextColor(activity.getColor(R.color.key_text))
        actions(
            secondary = R.string.update_close to { dialog.dismiss() },
            primary = if (retry && file != null) {
                R.string.update_retry to { install() }
            } else {
                R.string.update_view to {
                    dialog.dismiss()
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.page)))
                }
            },
        )
    }

    private fun reason(e: Throwable) = when (e) {
        is Updater.Failure -> e.message.orEmpty()
        else -> activity.getString(R.string.update_err_network)
    }

    private fun actions(secondary: Pair<Int, () -> Unit>, primary: Pair<Int, () -> Unit>? = null) {
        this.secondary.setText(secondary.first)
        this.secondary.setOnClickListener { secondary.second() }
        this.primary.visibility = if (primary == null) View.GONE else View.VISIBLE
        primary?.let { (label, action) ->
            this.primary.setText(label)
            this.primary.setOnClickListener { action() }
        }
    }

    private fun button(style: Int) = Button(activity, null, 0, style).apply { minWidth = px(84f) }

    private fun text(value: String, sizeSp: Float, color: Int, font: Int = R.font.fluvent_sans_regular) =
        TextView(activity).apply {
            text = value
            typeface = activity.resources.getFont(font)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(activity.getColor(color))
        }

    private fun block(top: Float) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(top) }

    private fun px(dp: Float) = activity.dp(dp).toInt()
}
