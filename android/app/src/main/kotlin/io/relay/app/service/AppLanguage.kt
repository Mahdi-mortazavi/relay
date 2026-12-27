package io.relay.app.service

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * The language Relay is in. From Android 13 the system keeps it, so Relay's own row and Android's
 * "App language" page are one setting. Before that Relay keeps it, and everything that writes text
 * takes its words from [words].
 */
object AppLanguage {
    const val SYSTEM = ""
    const val ENGLISH = "en"
    const val PERSIAN = "fa"

    private val _changes = MutableStateFlow(0)

    /** Counts the changes, for what is already on the screen outside the app. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun changed() = _changes.update { it + 1 }

    /** One of the three above. */
    fun current(context: Context): String {
        val tag = if (Build.VERSION.SDK_INT >= 33) manager(context).applicationLocales.toLanguageTags() else Settings(context).language
        return when {
            tag.startsWith(PERSIAN) -> PERSIAN
            tag.startsWith(ENGLISH) -> ENGLISH
            else -> SYSTEM
        }
    }

    /** From Android 13 the system draws the screen again by itself; before that the caller does. */
    fun set(context: Context, language: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            manager(context).applicationLocales = LocaleList.forLanguageTags(language)
        } else {
            Settings(context).language = language
            setDefault(language)
            changed()
        }
    }

    /** A choice made before this phone was updated to Android 13 is handed over, once. */
    fun handOver(context: Context) {
        val settings = Settings(context)
        if (Build.VERSION.SDK_INT < 33 || settings.language == SYSTEM) return
        val chosen = settings.language
        settings.language = SYSTEM
        if (manager(context).applicationLocales.isEmpty) set(context, chosen)
    }

    /** For an activity to stand on: [context] in Relay's language. */
    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val language = Settings(context).language
        setDefault(language)
        if (language == SYSTEM) return context
        // Only what is set here is replaced, so the font size and the dark theme stay the phone's.
        val only = Configuration().apply {
            fontScale = 0f
            setLocale(Locale.forLanguageTag(language))
        }
        return context.createConfigurationContext(only)
    }

    /** For a service, a notice, the tile and the widget: where to take words from. */
    fun words(context: Context): Context =
        if (Build.VERSION.SDK_INT >= 33) context else wrap(context.applicationContext)

    /** What Android's own helpers for dates and numbers follow. */
    private fun setDefault(language: String) {
        val locale = if (language == SYSTEM) {
            Resources.getSystem().configuration.locales[0]
        } else {
            Locale.forLanguageTag(language)
        }
        if (Locale.getDefault() != locale) Locale.setDefault(locale)
    }

    @RequiresApi(33)
    private fun manager(context: Context) = context.getSystemService(LocaleManager::class.java)
}
