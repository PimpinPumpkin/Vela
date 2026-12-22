package app.vela.ui.place

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.mutableStateOf
import app.vela.core.phototext.LanguageHint
import app.vela.core.phototext.OfflineCountryLanguages
import app.vela.core.phototext.OfflineLine
import app.vela.core.phototext.OfflineOcrMath
import app.vela.core.phototext.OfflineParagraphs
import app.vela.core.phototext.OfflinePhotoPolicy
import app.vela.core.phototext.PhotoBilingual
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
 * Reads the text of a photo and translates it, all on the phone: [OfflineOcrEngine] reads, [OfflineTranslatorWeb]
 * translates. Nothing of the photo is sent anywhere. The languages are downloads the user makes once ([OfflinePhotoAddon]).
 */
internal object OfflinePhotoTranslate {
    private var store: PhotoTextStore? = null

    /** Filed under this in place of a language: a photo that was only read. */
    private const val READ_ONLY = "-"

    /** What the last press is missing; the viewer shows it with a way to get it. */
    val notice = mutableStateOf<PhotoNotice?>(null)

    @Synchronized private fun store(context: Context): PhotoTextStore =
        store ?: PhotoTextStore(java.io.File(context.cacheDir, "photo-translations.json")).also { store = it }

    /**
     * Translates the photo at [url] into [target]. [explicitLang] is the source language the user picked, [country] the
     * place's. With [readOnly] the text is only read, which needs no language pack; it comes back as [PhotoTranslateResult.SameLanguage].
     */
    suspend fun translate(
        context: Context, url: String, target: String, explicitLang: String?, country: String?, readOnly: Boolean = false,
    ): PhotoTranslateResult = withContext(Dispatchers.IO) {
        notice.value = null
        if (readOnly) store(context).get(url, READ_ONLY)?.let { return@withContext PhotoTranslateResult.SameLanguage(it) }
        store(context).get(url, target, explicitLang.orEmpty())?.let {
            return@withContext if (it.isSameLanguageOnly) PhotoTranslateResult.SameLanguage(it) else PhotoTranslateResult.Success(it)
        }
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
                if (readOnly) {
                    val read = PhotoText(lines.map { OfflineOcrMath.toPhotoLine(it, "", bmp.width, bmp.height) }, "", target)
                    val done = withContext(Dispatchers.Default) { withSampledBackgrounds(read, bmp) }
                    store(context).put(url, READ_ONLY, "", done)
                    return@withContext PhotoTranslateResult.SameLanguage(done)
                }
                val script = OfflinePhotoPolicy.photoScript(lines.map { it.text })
                val hint = LanguageHint(explicitLang, OfflineCountryLanguages.of(country), lines.map { it.text })
                val pack = OfflinePhotoPolicy.packFor(script, target, OfflinePhotoAddon.installedTranslators(context), hint)
                if (pack == null) {
                    notice.value = PhotoNotices.missing(OfflinePhotoAddon.manifest, installed, script, target, hint)
                    return@withContext PhotoTranslateResult.NeedsDownload
                }
                val out = PhotoBilingual.apply(
                    translateLines(context, pack, lines, bmp.width, bmp.height), target, bmp.width.toFloat() / bmp.height.coerceAtLeast(1),
                )
                android.util.Log.i(
                    PHOTO_TRANSLATE_TAG,
                    "done ms=${android.os.SystemClock.elapsedRealtime() - t0} read_ms=${tRead - t0} lines=${lines.size} pack=${pack.id} " +
                        "translated=${out.translated} already_there=${out.skippedBilingual}",
                )
                val done = when {
                    out.translated == 0 && out.skippedBilingual > 0 -> withContext(Dispatchers.Default) { withSampledBackgrounds(out.text, bmp) }.asSameLanguage()
                    out.text.lines.all { it.translated.isBlank() } -> return@withContext PhotoTranslateResult.NoText
                    else -> withContext(Dispatchers.Default) { withSampledBackgrounds(out.text, bmp) }
                }
                store(context).put(url, target, explicitLang.orEmpty(), done)
                if (done.isSameLanguageOnly) PhotoTranslateResult.SameLanguage(done) else PhotoTranslateResult.Success(done)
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

    /** Samples each line's local background from the photo itself. */
    private fun withSampledBackgrounds(text: PhotoText, bitmap: Bitmap): PhotoText {
        val w = bitmap.width; val h = bitmap.height
        if (w <= 0 || h <= 0 || text.lines.isEmpty()) return text
        val pixels = IntArray(w * h)
        runCatching { bitmap.getPixels(pixels, 0, w, 0, 0, w, h) }.onFailure { return text }
        val lines = text.lines.map { line ->
            // The ring is read around the clamped, rotated box, so a tilted banner samples its own banner.
            val q = clampQuadToPhoto(line.quad) ?: return@map line.copy(sampledBackgroundArgb = null, sampledGradientEndArgb = null)
            val b = rotatedBoundsPx(q, w, h)
            val ring = patchRingPx(q.height * h)
            // Uniform ring: its median; busy ring: the background cluster inside the box. The ink rides in textColorArgb.
            val look = decideLineLook(pixels, w, h, b[0], b[1], b[2], b[3], ring, line.textColorArgb)
            val ink = inkStats(pixels, w, h, b[0], b[1], b[2], b[3])
            val fill = look.fillArgb?.let { f -> if (look.fillEndArgb == null) refinedFill(pixels, w, h, b[0], b[1], b[2], b[3], ring, f) else f }
            line.copy(sampledBackgroundArgb = fill, sampledGradientEndArgb = look.fillEndArgb, textColorArgb = solidInk(look, fill, pixels, w, h, b),
                inkRunPx = ink.strokePx, letterGap = ink.gapRel)
        }
        return text.copy(lines = lines)
    }

    /** The line's own type color (stroke cores), contrast-checked against its fill; the cluster median when no core is found. */
    private fun solidInk(look: LineLook, fill: Long?, pixels: IntArray, w: Int, h: Int, b: IntArray): Long {
        if (fill == null) return look.inkArgb
        val core = solidInkArgb(pixels, w, h, b[0], b[1], b[2], b[3], fill) ?: return look.inkArgb
        return readableInk(fill, core)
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
        val photoLines = lines.mapIndexed { i, l -> OfflineOcrMath.toPhotoLine(l, translated[i].orEmpty(), w, h) }
        return PhotoText(photoLines, pack.from, pack.to)
    }

    /** The viewer's own cached copy when there is one ; the photo is never uploaded. */
    private suspend fun loadBitmap(context: Context, url: String): Pair<Bitmap, Boolean>? {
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
