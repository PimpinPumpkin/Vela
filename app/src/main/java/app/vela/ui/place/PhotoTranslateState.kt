package app.vela.ui.place

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.vela.R
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.core.phototext.OfflineScript
import app.vela.core.phototext.PhotoText

/** The country of the open place ("JP"), which helps to tell the language of its photos. */
internal object PhotoPlace {
    @Volatile var country: String? = null
}

/**
 * Translate in the photo viewer. Once pressed it stays on until it is pressed again or the viewer closes, and each photo
 * that comes to rest is read then, never one only swiped past. A photo without text, or already in the reader's language,
 * is answered once. While Bing may read ([app.vela.ui.BingPhotos]) a photo is sent only by a press on it: Translate goes
 * off when another photo comes to rest.
 */
internal class PhotoTranslateState(val country: String?) {
    var on by mutableStateOf(false)
        private set
    private var settledPage by mutableIntStateOf(-1)
    private var pressedPage = -1
    private val failed = mutableStateMapOf<Int, Boolean>()
    private val answered = mutableStateMapOf<Int, Boolean>()
    private val translated = mutableStateMapOf<Int, PhotoText>()

    /** The source language the user picked on the chip; one place's photos share a language. */
    var pickedLanguage by mutableStateOf<String?>(null)
        private set

    fun toggle(page: Int, scrolling: Boolean) {
        if (on) off()
        else { on = true; pressedPage = if (scrolling) -1 else page; if (!scrolling) settledPage = page }
    }

    fun settled(page: Int) {
        if (on && page >= 0 && pickedLanguage == null && app.vela.ui.BingPhotos.allowed()) {
            if (pressedPage < 0) pressedPage = page else if (page != pressedPage) off()
        }
        settledPage = page
    }

    private fun off() { on = false; failed.clear(); answered.clear() }

    fun pickLanguage(code: String) { pickedLanguage = code; answered.clear(); failed.clear() }

    /** The translation shown on [page], or null. */
    fun shown(page: Int): PhotoText? = translated[page].takeIf { on }

    fun scriptOf(text: PhotoText): OfflineScript = OfflinePhotoPolicy.photoScript(text.lines.map { it.original })

    fun wants(page: Int): Boolean =
        on && (translated.containsKey(page) || failed.containsKey(page) || photoTranslateShouldSend(on, page, settledPage, answered.containsKey(page), blocked = false))

    fun answered(page: Int): Boolean = answered.containsKey(page)

    fun result(page: Int, text: PhotoText) { translated[page] = text }

    /** The page says what came of it once: no text, already in the reader's language, or a failure. */
    fun answer(context: Context, page: Int, current: Int, message: Int?) {
        if (page != current) return
        if (message == R.string.place_photo_translate_failed || message == null) failed[page] = true else answered[page] = true
        if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun rememberPhotoTranslate(page: Int, scrolling: Boolean): PhotoTranslateState {
    val state = remember { PhotoTranslateState(PhotoPlace.country) }
    LaunchedEffect(page, scrolling) {
        if (scrolling) state.settled(-1)
        else {
            kotlinx.coroutines.delay(PHOTO_TRANSLATE_SETTLE_MS)
            state.settled(page)
        }
    }
    return state
}
