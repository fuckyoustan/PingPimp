package org.pingpimp.tweaks

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Per-app language control. The default ([SYSTEM]) follows the device
 * language — exactly what Android does when no per-app locale is set.
 *
 * - API 33+: the choice is handed to [android.app.LocaleManager], which
 *   persists it, recreates activities and also lists the app under system
 *   per-app language settings (paired with `localeConfig` in the manifest).
 * - API < 33: [wrap] attaches the saved locale in `attachBaseContext` and the
 *   activity is recreated on change.
 */
object Language {
    const val SYSTEM = "system"

    /** Tag shown in Settings: system default plus the translated locales. */
    val OPTIONS = listOf(SYSTEM, "en", "id", "ar", "ja", "ru", "ms", "th", "zh-CN")

    /** True when the tag selects a concrete language rather than the system one. */
    fun isExplicit(tag: String): Boolean = tag != SYSTEM

    /** Applies the per-app locale on API 33+; older versions use [wrap]. */
    fun apply(context: Context, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(android.app.LocaleManager::class.java) ?: return
            manager.applicationLocales =
                if (isExplicit(tag)) LocaleList.forLanguageTags(tag) else LocaleList.getEmptyLocaleList()
        }
    }

    /**
     * Pre-33: wraps the activity base context with the saved locale. On 33+
     * the LocaleManager handles everything, so the context passes through.
     */
    fun wrap(context: Context, tag: String): Context {
        if (!isExplicit(tag) || Build.VERSION.SDK_INT >= 33) return context
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }
}
