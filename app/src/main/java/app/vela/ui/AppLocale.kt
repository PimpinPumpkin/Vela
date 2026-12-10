package app.vela.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.mutableStateOf
import app.vela.core.i18n.NavStringsRegistry
import java.util.Locale

/**
 * App language preference — **follow the system locale by default, or override to a specific language**
 * (like Google Maps' in-app language setting). A process-wide reactive holder + persisted pref, mirroring
 * [app.vela.ui.theme.AppTheme] / [Units]. Setting it drives everything Vela renders in the user's
 * language: the `strings.xml` UI chrome, the scrape locale (hl/gl), and the GENERATED nav text (via
 * [NavStringsRegistry]) unless [directions] picks another language for it. Resolved to an actual
 * [Locale] by [effective] and [directionsEffective].
 *
 * Set EXPLICITLY here (main thread, startup + on change) and read from the registry at the leaf, rather
 * than calling `Locale.getDefault()` deep in the nav/TTS code (which runs off the main thread).
 */
object AppLocale {
    /** "" = follow the system; otherwise a language code ("en", "fr", "de", …). */
    val language = mutableStateOf("")

    /** The locale the screen's own strings are in, set by MainActivity each time it is created. A
     *  language picked for Vela in the system settings changes it and not [effective]. Null before
     *  the first screen. */
    val shown = mutableStateOf<Locale?>(null)

    /** The directions language: "" = the same as the app; otherwise a code from [SUPPORTED].
     *  It drives the generated nav text and the voice, so the menus can stay in one language
     *  while turns are shown and spoken in another (issue 701). */
    val directions = mutableStateOf("")

    /** The languages Vela's generated nav voice is translated into (and, rolling out, the UI chrome).
     *  This is the source of truth for the in-app language picker — keep it in sync with the NavStrings
     *  table in :core. */
    // "he" is the modern Hebrew code the picker + NavStrings use; the Android RESOURCES live in the
    // legacy-qualifier folder res/values-iw (AAPT's Hebrew qualifier), and the platform maps a "he"
    // locale onto values-iw, so the two agree. (Same legacy-pair handling as id/in, yi/ji.)
    val SUPPORTED = listOf("en", "fr", "de", "es", "it", "pt", "pt-BR", "nl", "ru", "pl", "sv", "uk", "hu", "ro", "et", "mt", "zh", "zh-TW", "ja", "th", "he", "fa")

    private val ENDONYMS = mapOf(
        "en" to "English", "fr" to "Français", "de" to "Deutsch", "es" to "Español",
        "it" to "Italiano", "pt" to "Português (Portugal)", "pt-BR" to "Português (Brasil)", "nl" to "Nederlands", "ru" to "Русский",
        "pl" to "Polski", "sv" to "Svenska", "uk" to "Українська", "hu" to "Magyar", "ro" to "Română", "et" to "Eesti", "mt" to "Malti",
        "zh" to "简体中文", "zh-TW" to "繁體中文（台灣）", "ja" to "日本語", "th" to "ไทย", "he" to "עברית", "fa" to "فارسی",
    )

    /** The language's own name (endonym) — what a speaker of it expects to see in a language list. */
    fun endonym(code: String): String = ENDONYMS[code] ?: code.replaceFirstChar { it.uppercase() }

    /** The supported language closest to the device/system locale. Used when the user turns OFF
     *  "follow system language" so the revealed picker starts on a sensible current choice instead
     *  of nothing; falls back to English when the system language isn't one Vela ships. */
    fun deviceDefaultSupported(): String {
        val sys = Locale.getDefault()
        // Chinese needs the script split: Traditional regions/scripts map to the zh-TW entry.
        if (sys.language == "zh") {
            return if (NavStringsRegistry.tagOf(sys) == "zh-tw") "zh-TW" else "zh"
        }
        // Portuguese splits by country: values-pt is European, values-pt-rBR Brazilian.
        if (sys.language == "pt") return if (sys.country == "BR") "pt-BR" else "pt"
        return sys.language.takeIf { it in SUPPORTED } ?: "en"
    }

    fun init(context: Context) {
        language.value = prefs(context).getString(KEY, "") ?: ""
        directions.value = prefs(context).getString(KEY_DIRECTIONS, "") ?: ""
        apply()
    }

    /** Set by the hosting Activity so a language change can re-create it (to re-read localized
     *  resources). Null until an Activity registers it. */
    var onLocaleChanged: (() -> Unit)? = null

    fun set(context: Context, langCode: String) {
        val changed = langCode != language.value
        language.value = langCode
        prefs(context).edit().putString(KEY, langCode).apply()
        apply()
        // Re-create the Activity so `stringResource`/`getString` re-resolve in the new language
        // (the nav voice already switched via apply()); no-op when nothing actually changed.
        if (changed) onLocaleChanged?.invoke()
    }

    /** Set the directions language ("" = the same as the app). Only the nav text and the voice
     *  read it, so no Activity re-create is needed. */
    fun setDirections(context: Context, langCode: String) {
        directions.value = langCode
        prefs(context).edit().putString(KEY_DIRECTIONS, langCode).apply()
        apply()
    }

    /** The resolved directions locale: the override when set, else [effective]. */
    fun directionsEffective(): Locale = directions.value.takeIf { it.isNotBlank() }
        ?.let { Locale.forLanguageTag(it) } ?: effective()

    /** The resolved locale — the system default when following the system, else the override.
     *  Hyphenated codes ("zh-TW") need [Locale.forLanguageTag]; `Locale("zh-TW")` would create a
     *  bogus lowercase "zh-tw" LANGUAGE and match nothing. */
    fun effective(): Locale = language.value.takeIf { it.isNotBlank() }
        ?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()

    /** The locale a calendar is drawn in (issue #934): the app language for month and day names,
     *  the device's region for the first day of the week. A picked language has no region, and a
     *  calendar in it alone takes the language's home region ("en" is the US, Sunday first). */
    fun calendarLocale(): Locale {
        val device = Resources.getSystem().configuration.locales.get(0) ?: return effective()
        return calendarLocale(language.value, device)
    }

    /** [calendarLocale] for a language pref and a device locale. Following the system, the device
     *  locale as it is. Otherwise the language gets the device's region; a language that names its
     *  own region (pt-BR, zh-TW) keeps it for the names and takes the device's as `rg`. The device's
     *  `fw` (Android 14's first day of week) and `rg` keywords come along. */
    internal fun calendarLocale(appLanguage: String, device: Locale): Locale {
        if (appLanguage.isBlank()) return device
        val app = Locale.forLanguageTag(appLanguage)
        val b = Locale.Builder().setLocale(app)
        val region = device.country
        if (app.country.isEmpty()) runCatching { b.setRegion(region) }
        else if (region.isNotEmpty() && region != app.country) {
            runCatching { b.setUnicodeLocaleKeyword("rg", region.lowercase(Locale.ROOT) + "zzzz") }
        }
        for (key in CALENDAR_KEYS) {
            val value = device.getUnicodeLocaleType(key) ?: continue
            runCatching { b.setUnicodeLocaleKeyword(key, value) }
        }
        return b.build()
    }

    /** Device keywords that decide a calendar's week: first day, and region override. Not `nu`:
     *  the device language's digits do not belong in another language's calendar. */
    private val CALENDAR_KEYS = listOf("fw", "rg")

    /** The device's own locale, captured on the first [wrap] BEFORE any override touches the JVM
     *  default - the value to restore when the user goes back to following the system. */
    private var systemDefault: Locale? = null

    /** Wrap a base [Context] with the chosen language so `stringResource`/`getString` resolve to it,
     *  and with [density] ([AdaptiveDensity.override]) when there is one. Both go into one override
     *  that sets only those fields: a context made from another configuration context drops the
     *  first one's override, and a full copy of the configuration would freeze the rest of it
     *  (window size, orientation, font scale) as it was when the Activity was created.
     *  Reads the pref directly (it runs from `attachBaseContext`, before [init]). When FOLLOWING the
     *  system it also RESTORES `Locale.getDefault()`: `setDefault` is process-global and survived the
     *  activity re-create, so after switching Russian back to English the parking-history dates kept
     *  printing Russian months and the place scrape kept fetching hl=ru until the process died
     *  (user 2026-07-10). */
    fun wrap(base: Context, density: Configuration? = null): Context {
        if (systemDefault == null) systemDefault = Locale.getDefault()
        val lang = prefs(base).getString(KEY, "").orEmpty()
        val delta = if (density != null) Configuration(density) else Configuration()
        if (lang.isBlank()) {
            systemDefault?.let { if (Locale.getDefault() != it) Locale.setDefault(it) }
            syncAcceptLanguage()
            return if (density != null) base.createConfigurationContext(delta) else base
        }
        val locale = Locale.forLanguageTag(lang) // handles hyphenated tags like zh-TW
        Locale.setDefault(locale)
        syncAcceptLanguage()
        delta.setLocale(locale)
        // The RTL/LTR direction from the chosen locale, so Hebrew and Persian flip the layout.
        // MainActivity also provides the same direction to Compose.
        delta.setLayoutDirection(locale)
        return base.createConfigurationContext(delta)
    }

    /** Native Google requests name the same languages the WebViews do: both read the default locale
     *  list (the picked language first, then the system's), through Chrome's own expansion. */
    private fun syncAcceptLanguage() {
        app.vela.core.data.google.BrowserHeaders.acceptLanguage = app.vela.core.data.google.BrowserHeaders
            .acceptLanguageFor(android.os.LocaleList.getDefault().toLanguageTags().split(','))
    }

    /** Push the resolved locale into the app's locale-aware subsystems. */
    private fun apply() {
        NavStringsRegistry.setLocale(directionsEffective())
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "app_language"
    private const val KEY_DIRECTIONS = "directions_language"
}
