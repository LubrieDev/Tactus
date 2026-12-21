package dev.tactus.keyboard

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language of the app and the keyboard's labels, not of its dictionary.
 *
 * From Android 13 it is the system's per-app language, so the choice here and the one in the
 * system settings are the same. Before that, it is kept in the preferences and applied by hand.
 */
enum class AppLanguage(val tag: String?) {
    SYSTEM(null),
    ENGLISH("en"),
    SPANISH("es");

    companion object {
        private const val PREF = "app_language"
        private val perAppLocales get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun current(context: Context): AppLanguage {
            val tag = if (perAppLocales) {
                context.getSystemService(LocaleManager::class.java).applicationLocales.get(0)?.language
            } else {
                context.prefs().getString(PREF, null)
            }
            return entries.firstOrNull { it.tag != null && it.tag == tag } ?: SYSTEM
        }

        fun set(activity: Activity, language: AppLanguage) {
            if (language == current(activity)) return
            if (perAppLocales) {
                // Android recreates the activity itself.
                activity.getSystemService(LocaleManager::class.java).applicationLocales =
                    language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
            } else {
                activity.prefs().edit().apply {
                    if (language.tag == null) remove(PREF) else putString(PREF, language.tag)
                }.apply()
                activity.recreate()
            }
        }

        /** Before Android 13: the activity's context in the chosen language. */
        fun wrap(base: Context): Context {
            if (perAppLocales) return base
            val tag = base.prefs().getString(PREF, null) ?: return base
            val config = Configuration(base.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            return base.createConfigurationContext(config)
        }

        /**
         * Puts the chosen language into the keyboard's resources, on every version: since Android
         * 12L the keyboard is a window context, which neither the per-app language reaches nor can
         * be wrapped. Says whether it changed.
         */
        @Suppress("DEPRECATION")
        fun applyTo(context: Context): Boolean {
            val wanted = current(context).tag
                ?.let { LocaleList(Locale.forLanguageTag(it)) }
                ?: Resources.getSystem().configuration.locales
            val resources = context.resources
            if (resources.configuration.locales == wanted) return false
            val config = Configuration(resources.configuration)
            config.setLocales(wanted)
            resources.updateConfiguration(config, resources.displayMetrics)
            return true
        }
    }
}
