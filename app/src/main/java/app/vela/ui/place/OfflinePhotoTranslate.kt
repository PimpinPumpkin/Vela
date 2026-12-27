package app.vela.ui.place

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.mutableStateOf
import app.vela.core.config.CalibrationStore
import app.vela.core.phototext.BingPhoto
import app.vela.core.phototext.BingPhotoReader
import app.vela.core.phototext.LanguageHint
import app.vela.core.phototext.OfflineCountryLanguages
import app.vela.core.phototext.OfflineLine
import app.vela.core.phototext.OfflineOcrMath
import app.vela.core.phototext.OfflineParagraphs
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.core.phototext.PhotoBilingual
import app.vela.core.phototext.PhotoCents
import app.vela.core.phototext.PhotoLanguages
import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoNotice
import app.vela.core.phototext.PhotoNotices
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextStore
import app.vela.core.phototext.asSameLanguage
import app.vela.core.phototext.isSameLanguageOnly
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What one press of Translate can come back as. */
internal sealed interface PhotoTranslateResult {
    data class Success(val text: PhotoText) : PhotoTranslateResult
    object NoText : PhotoTranslateResult

    /** The photo is already in the reader's language: its lines, with no translation. */
    data class SameLanguage(val text: PhotoText) : PhotoTranslateResult

    /** Something has to be downloaded first ([OfflinePhotoTranslate.notice]). */
    object NeedsDownload : PhotoTranslateResult
    object Failure : PhotoTranslateResult
}

/**
 * Reads the text of a photo and translates it. With "Translate photos with Microsoft Bing" on, Bing does both
 * ([BingPhotoReader]) and the photo is sent to Microsoft. Otherwise, and when Bing gives no answer, the phone does:
 * [OfflineOcrEngine] reads, [OfflineTranslatorWeb] translates, nothing of the photo leaves it, and the languages are
 * downloads the user makes once ([OfflinePhotoAddon]).
 */
internal object OfflinePhotoTranslate {
    private var store: PhotoTextStore? = null

    /** One for the process, so Bing's page key and its rest after a refusal last from one photo to the next. */
    private val bing by lazy { BingPhotoReader(okhttp3.OkHttpClient()) }

    /** What the last press is missing; the viewer shows it with a way to get it. */
    val notice = mutableStateOf<PhotoNotice?>(null)

    @Synchronized private fun store(context: Context): PhotoTextStore =
        store ?: PhotoTextStore(java.io.File(context.cacheDir, "photo-translations-2.json")).also { store = it }

    /** Translates the photo at [url] into [target]. [explicitLang] is the source language the user picked, [country] the place's. */
    suspend fun translate(context: Context, url: String, target: String, explicitLang: String?, country: String?): PhotoTranslateResult = withContext(Dispatchers.IO) {
        notice.value = null
        store(context).get(url, target, explicitLang.orEmpty())?.let {
            return@withContext if (it.isSameLanguageOnly) PhotoTranslateResult.SameLanguage(it) else PhotoTranslateResult.Success(it)
        }
        // A language picked on the chip is one of the phone's own.
        if (explicitLang == null && app.vela.ui.BingPhotos.allowed()) online(context, url, target)?.let { return@withContext it }
        val installed = OfflinePhotoAddon.installedIds(context)
        PhotoNotices.missing(OfflinePhotoAddon.manifest, installed, null, target)?.let {
            notice.value = it
            return@withContext PhotoTranslateResult.NeedsDownload
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        try {
            val loaded = loadBitmap(context, url.atWidth(1280)) ?: return@withContext PhotoTranslateResult.Failure
            try {
                val bmp = loaded.first
                val lines = OfflineOcrMath.readingOrder(OfflineOcrEngine.read(context, bmp))
                val tRead = android.os.SystemClock.elapsedRealtime()
                if (lines.isEmpty()) return@withContext PhotoTranslateResult.NoText
                val script = OfflinePhotoPolicy.photoScript(lines.map { it.text })
                val hint = LanguageHint(explicitLang, OfflineCountryLanguages.of(country), lines.map { it.text })
                val pack = OfflinePhotoPolicy.packFor(script, target, OfflinePhotoAddon.installedTranslators(context), hint)
                if (pack == null) {
                    notice.value = PhotoNotices.missing(OfflinePhotoAddon.manifest, installed, script, target, hint)
                    return@withContext PhotoTranslateResult.NeedsDownload
                }
                // Small raised cents are read as plain digits: the photo's own pixels give them their point back.
                val out = finish(translateLines(context, pack, lines, bmp.width, bmp.height), target, bmp)
                android.util.Log.i(
                    PHOTO_TRANSLATE_TAG,
                    "done ms=${android.os.SystemClock.elapsedRealtime() - t0} read_ms=${tRead - t0} lines=${lines.size} pack=${pack.id} " +
                        "translated=${out.translated} already_there=${out.skippedBilingual}",
                )
                keep(context, url, target, explicitLang.orEmpty(), out)
            } finally {
                if (loaded.second) runCatching { loaded.first.recycle() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.w(PHOTO_TRANSLATE_TAG, "failed: $e")
            PhotoTranslateResult.Failure
        }
    }

    /** Has Bing read the photo. Null: it gave no answer, and the phone reads it. */
    private suspend fun online(context: Context, url: String, target: String): PhotoTranslateResult? = try {
        loadBitmap(context, url.atWidth(BingPhoto.MAX_SIDE))?.let { loaded ->
            try {
                val bmp = loaded.first
                val t0 = android.os.SystemClock.elapsedRealtime()
                val read = bing.read(jpegToSend(bmp), bmp.width, bmp.height, target, CalibrationStore.latest.userAgent)
                android.util.Log.i(PHOTO_TRANSLATE_TAG, "bing ms=${android.os.SystemClock.elapsedRealtime() - t0} lines=${read?.lines?.size ?: "none"}")
                when {
                    read == null -> null
                    read.lines.isEmpty() -> PhotoTranslateResult.NoText
                    else -> {
                        val text = onlineText(read, target, bmp.width, bmp.height)
                        // Every line came back as it was: the photo is already in the reader's language.
                        if (text.lines.all { it.translated.isBlank() }) {
                            val same = text.asSameLanguage()
                            store(context).put(url, target, "", same)
                            PhotoTranslateResult.SameLanguage(same)
                        } else {
                            keep(context, url, target, "", finish(text, target, bmp))
                        }
                    }
                }
            } finally {
                if (loaded.second) runCatching { loaded.first.recycle() }
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        android.util.Log.w(PHOTO_TRANSLATE_TAG, "bing failed: ${e.javaClass.simpleName}")
        null
    }

    /** The photo as it is sent: no longer than [BingPhoto.MAX_SIDE], written again from its pixels, so no place or camera data goes with it. */
    private fun jpegToSend(bmp: Bitmap): ByteArray {
        val k = minOf(1f, BingPhoto.MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height))
        val small = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true) else bmp
        try {
            return java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        } finally {
            if (small !== bmp) small.recycle()
        }
    }

    /** Bing's reading as the overlay's lines. A line that came back unchanged has nothing to draw over it. */
    private fun onlineText(read: BingPhoto.Reading, target: String, w: Int, h: Int): PhotoText {
        val at = java.util.IdentityHashMap<OfflineLine, Int>().apply { read.lines.forEachIndexed { i, l -> put(l, i) } }
        val lines = OfflineOcrMath.readingOrder(read.lines)
        val translated = lines.map { line -> read.translated[at.getValue(line)].takeUnless { it.trim().equals(line.text.trim(), ignoreCase = true) }.orEmpty() }
        val languages = lines.map { read.languages[at.getValue(it)] }
        // Bing translates each line by itself, so none are joined: joined, two dishes were drawn as one.
        val photoLines = photoLines(lines, translated, emptyList(), w, h).mapIndexed { i, l -> l.copy(sourceLanguage = languages[i]) }
        // The chip names the language most of the foreign letters are in.
        val source = photoLines.filter { it.translated.isNotBlank() && !PhotoLanguages.match(it.sourceLanguage, target) }
            .groupBy { it.sourceLanguage }.maxByOrNull { (_, v) -> v.sumOf { l -> l.original.count { it.isLetter() } } }?.key.orEmpty()
        return PhotoText(photoLines, source, target, online = true)
    }

    /** What both readers' lines go through before they are drawn. */
    private fun finish(text: PhotoText, target: String, bmp: Bitmap): PhotoBilingual.Outcome {
        // Small raised cents are read as plain digits: the photo's own pixels give them their point back.
        val read = PhotoCents.fix(text, PhotoMenuPaint.pixelsOf(bmp), bmp.width, bmp.height)
        return PhotoBilingual.apply(read, target, bmp.width.toFloat() / bmp.height.coerceAtLeast(1), split = false)
    }

    private fun keep(context: Context, url: String, target: String, explicit: String, out: PhotoBilingual.Outcome): PhotoTranslateResult {
        val done = when {
            out.translated == 0 && out.skippedBilingual > 0 -> out.text.asSameLanguage()
            out.text.lines.all { it.translated.isBlank() } -> return PhotoTranslateResult.NoText
            else -> out.text
        }
        // A reading the phone made while Bing was due is not kept, so the next look asks Bing again.
        if (done.online || explicit.isNotEmpty() || !app.vela.ui.BingPhotos.allowed()) store(context).put(url, target, explicit, done)
        return if (done.isSameLanguageOnly) PhotoTranslateResult.SameLanguage(done) else PhotoTranslateResult.Success(done)
    }

    private fun photoLines(lines: List<OfflineLine>, translated: List<String>, paras: List<List<Int>>, w: Int, h: Int): List<PhotoLine> {
        val paragraphOf = IntArray(lines.size) { -1 }
        paras.forEachIndexed { pi, p -> for (li in p) paragraphOf[li] = pi }
        return lines.mapIndexed { i, l -> OfflineOcrMath.toPhotoLine(l, translated[i], w, h).copy(paragraph = paragraphOf[i]) }
    }

    /** Paragraphs are translated whole, then dealt back onto their lines (see [OfflineParagraphs]). */
    private suspend fun translateLines(
        context: Context, pack: app.vela.core.phototext.OfflineAddonPack, lines: List<OfflineLine>, w: Int, h: Int,
    ): PhotoText {
        val paras = OfflineParagraphs.group(lines)
        val inputs = paras.map { p -> OfflineParagraphs.joinText(p.map { lines[it].text }) }
        val outs = OfflineTranslatorWeb.translate(context, pack, inputs)
        val translated = arrayOfNulls<String>(lines.size)
        paras.forEachIndexed { pi, p ->
            val parts = OfflineParagraphs.splitTranslation(outs.getOrElse(pi) { "" }, p.map { lines[it].text })
            p.forEachIndexed { k, li -> translated[li] = parts.getOrElse(k) { "" } }
        }
        return PhotoText(photoLines(lines, translated.map { it.orEmpty() }, paras, w, h), pack.from, pack.to)
    }

    /** The viewer's own cached copy when there is one. */
    suspend fun loadBitmap(context: Context, url: String): Pair<Bitmap, Boolean>? {
        val request = ImageRequest.Builder(context).data(url).allowHardware(false).memoryCachePolicy(CachePolicy.READ_ONLY).build()
        val result = coil.Coil.imageLoader(context).execute(request)
        if (result !is SuccessResult) return null
        val d = result.drawable
        // A cached BitmapDrawable is Coil's and the viewer's: never recycled here.
        if (d is BitmapDrawable) return d.bitmap to false
        val w = d.intrinsicWidth.coerceAtLeast(1); val h = d.intrinsicHeight.coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h); d.draw(Canvas(b))
        return b to true
    }
}
