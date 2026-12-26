package app.vela.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.vela.R
import java.io.File

/**
 * The typeface Vela's own UI is drawn in (issue #252).
 *
 * The default is **Google Sans**, which Google put under the SIL Open Font License in December 2025
 * (google/fonts, `ofl/googlesans`). `res/font` holds four small static files cut out of it by
 * `scripts/build-ui-fonts.py`: Regular and Medium at the optical size for text and at the one for titles
 * (see [sansFamily]). They cover Latin, Greek, Cyrillic and Vietnamese; other scripts fall through to
 * the system font glyph by glyph. Its sibling Google Sans Flex and the Persian and Arabic Vazirmatn are
 * the other bundled choices, both under the same license. Android has no API to list the fonts a user
 * has installed, and the download-a-font-on-demand mechanism is served by Play Services, which our
 * users do not have.
 *
 * What IS possible, and is what this does: the user hands us a font file from their own storage and
 * we render with it. Vela never distributes it, never fetches it, and never uploads it - the file is
 * copied into app storage and read locally. Whatever someone is licensed to have on their own
 * device, they can use here.
 *
 * **This changes the app's UI text only, NOT map labels.** Those are drawn by MapLibre from
 * pre-generated signed-distance-field glyph atlases (see MapFonts), not from a system typeface:
 * turning an arbitrary TTF into those atlases means rendering every glyph range on-device, which is a
 * different project entirely. So a custom font restyles the sheets, search, settings and nav cards; the
 * street names on the map stay as they are.
 *
 * The choice lives in one immutable [AppFontState], swapped whole on every change, with a generation
 * counter that lets an import which finished late drop its file instead of undoing a newer choice.
 */
enum class FontChoice { SYSTEM, GOOGLE_SANS, FLEX, VAZIRMATN, CUSTOM }

/** One font choice: the family for text, the one for titles, and the name of the user's own file. */
data class AppFontState(
    val choice: FontChoice = FontChoice.SYSTEM,
    val family: FontFamily? = null,
    val displayFamily: FontFamily? = family,
    val customName: String? = null,
) {
    companion object {
        /** The platform font, as an explicit choice. */
        fun system() = AppFontState()

        /** A bundled font. [display] is the cut for titles where the font has one. */
        fun bundled(choice: FontChoice, body: FontFamily, display: FontFamily = body) = AppFontState(choice, body, display)

        /** The user's own file, for text and titles. */
        fun custom(family: FontFamily, name: String) = AppFontState(FontChoice.CUSTOM, family, family, name)
    }
}

/**
 * Whether a font import that started at [startedGeneration] may still take effect at [currentGeneration].
 * Every choice raises the counter, so an import that finds it raised was overtaken by a newer choice.
 */
internal fun shouldCommitFontImport(startedGeneration: Long, currentGeneration: Long): Boolean =
    startedGeneration == currentGeneration

object AppFont {

    // One value swapped whole, so a reader never sees the name of one choice with the family of another.
    private val holder = mutableStateOf(AppFontState())
    private val choiceLock = Any()
    private var generation = 0L

    /** The family to draw UI text in, or null for the platform default. Read in the theme. */
    val family: State<FontFamily?> = derivedStateOf { holder.value.family }

    /** The family for display, headline and large title sizes. The same as [family] except for Google
     *  Sans, which has a cut of its own for them. */
    val displayFamily: State<FontFamily?> = derivedStateOf { holder.value.displayFamily }

    /** File name the user picked, for display. Null unless a file of theirs is in use. */
    val customName: State<String?> = derivedStateOf { holder.value.customName }

    /** Which row of Settings > Appearance > Font is in use. */
    val choice: State<FontChoice> = derivedStateOf { holder.value.choice }

    /**
     * Google Sans is made for text in 400 and 500, and Vela's screens ask for SemiBold (600) and Bold
     * (700) in about a hundred places, which reads heavy in it: those are drawn in the Medium face.
     * Declaring 600 (700 and heavier resolve to it) stops Compose from faking a bold on top of Medium.
     */
    private fun sansFamily(regular: Int, medium: Int): FontFamily = FontFamily(
        Font(regular, FontWeight.Normal),
        Font(medium, FontWeight.Medium),
        Font(medium, FontWeight.SemiBold),
    )

    private fun googleSans() = AppFontState.bundled(
        FontChoice.GOOGLE_SANS,
        body = sansFamily(R.font.google_sans_text_regular, R.font.google_sans_text_medium),
        display = sansFamily(R.font.google_sans_regular, R.font.google_sans_medium),
    )

    /** One Font per weight the type scale uses, each pinning the variable font's weight axis. */
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    private fun flex() = AppFontState.bundled(
        FontChoice.FLEX,
        FontFamily(
            listOf(400, 500, 600, 700).map { w ->
                Font(
                    R.font.google_sans_flex,
                    weight = FontWeight(w),
                    variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(
                        androidx.compose.ui.text.font.FontVariation.weight(w),
                    ),
                )
            },
        ),
    )

    private fun vazirmatn() = AppFontState.bundled(
        FontChoice.VAZIRMATN,
        FontFamily(
            Font(R.font.vazirmatn_regular, FontWeight.Normal),
            Font(R.font.vazirmatn_medium, FontWeight.Medium),
            Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
            Font(R.font.vazirmatn_bold, FontWeight.Bold),
        ),
    )

    /** Take one of the fonts the app has, or the platform font: every [FontChoice] but CUSTOM, which
     *  needs a file ([setCustom]). */
    fun set(context: Context, choice: FontChoice) {
        val next = when (choice) {
            FontChoice.GOOGLE_SANS -> googleSans()
            FontChoice.FLEX -> flex()
            FontChoice.VAZIRMATN -> vazirmatn()
            FontChoice.SYSTEM -> AppFontState.system()
            FontChoice.CUSTOM -> return
        }
        synchronized(choiceLock) {
            generation++
            fontFile(context).delete()
            val e = prefs(context).edit().remove(KEY_NAME).remove(KEY_SYSTEM).remove(KEY_VAZIRMATN).remove(KEY_FLEX)
            when (choice) {
                FontChoice.FLEX -> e.putBoolean(KEY_FLEX, true)
                FontChoice.VAZIRMATN -> e.putBoolean(KEY_VAZIRMATN, true)
                FontChoice.SYSTEM -> e.putBoolean(KEY_SYSTEM, true)
                else -> Unit // the default is stored as no choice
            }
            e.apply()
            holder.value = next
        }
    }

    /** A font file is a few hundred KB; anything far past that is not a font we want to load. */
    private const val MAX_BYTES = 12L * 1024 * 1024

    /** Google Sans unless the user chose otherwise: a font file of their own, another bundled font, or
     *  the system font. */
    fun init(context: Context) {
        val p = prefs(context)
        val name = p.getString(KEY_NAME, null)
        if (name != null) {
            val f = fontFile(context)
            val fam = if (f.exists()) load(f) else null
            if (fam != null) return start(AppFontState.custom(fam, name))
            // Unreadable now (a corrupt copy): drop the choice and fall through to the default.
            f.delete(); p.edit().remove(KEY_NAME).apply()
        }
        start(
            when {
                p.getBoolean(KEY_SYSTEM, false) -> AppFontState.system()
                p.getBoolean(KEY_VAZIRMATN, false) -> vazirmatn()
                p.getBoolean(KEY_FLEX, false) -> flex()
                else -> googleSans()
            },
        )
    }

    private fun start(state: AppFontState) = synchronized(choiceLock) {
        generation++
        holder.value = state
    }

    /**
     * Adopt the font at [uri]. Returns false when it is not a usable font file, in which case
     * nothing changes - the file is validated by actually LOADING it before it is adopted, because
     * a rejected font that silently leaves the app in the system face reads as "the button did
     * nothing", and a corrupt one adopted blind would render every screen in the fallback face.
     * Returns true without adopting it when the user picked another font while the file was copied.
     */
    fun setCustom(context: Context, uri: Uri, displayName: String): Boolean {
        val started = synchronized(choiceLock) { generation }
        val tmp = File(context.filesDir, "fonts/incoming.tmp")
        tmp.parentFile?.mkdirs()
        val copied = runCatching {
            context.contentResolver.openInputStream(uri).use { input ->
                if (input == null) return false
                var total = 0L
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_BYTES) return@runCatching false
                        out.write(buf, 0, n)
                    }
                }
                total > 0
            }
        }.getOrDefault(false)
        if (!copied) { tmp.delete(); return false }
        val fam = load(tmp)
        if (fam == null) { tmp.delete(); return false }
        return synchronized(choiceLock) {
            if (!shouldCommitFontImport(started, generation)) {
                tmp.delete()
                return@synchronized true
            }
            if (!app.vela.core.util.AtomicFiles.replace(tmp, fontFile(context))) return@synchronized false
            generation++
            prefs(context).edit().putString(KEY_NAME, displayName)
                .remove(KEY_SYSTEM).remove(KEY_VAZIRMATN).remove(KEY_FLEX).apply()
            holder.value = AppFontState.custom(fam, displayName)
            true
        }
    }

    /**
     * null when the file is not a font the platform can parse. Compose's `Font(File)` does NOT
     * throw on bad data on API 26+: the platform builder returns null and Compose only finds out
     * at first draw, with an IllegalStateException in every screen that draws text. A PDF picked
     * by mistake was therefore adopted, persisted, re-adopted at the next launch, and the app
     * could not start until its data was cleared. So the platform builder is asked FIRST, on the
     * same file, and only a font it can actually build is wrapped for Compose.
     */
    private fun load(f: File): FontFamily? = runCatching {
        if (f.length() <= 0L) return null
        android.graphics.Typeface.Builder(f).build() ?: return null
        FontFamily(Font(f))
    }.getOrNull()

    private fun fontFile(c: Context) = File(c.filesDir, "fonts/ui.ttf")
    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_NAME = "ui_font_name"
    private const val KEY_SYSTEM = "ui_font_system"
    private const val KEY_VAZIRMATN = "ui_font_vazirmatn"
    private const val KEY_FLEX = "ui_font_flex"
}
