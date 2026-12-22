package app.vela.parking

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * Reads a photo of a parking sign on the phone, with Tesseract. The photo and its text never leave
 * the phone. The English model (4 MB) is not in the app: it is downloaded once, with the first
 * photo, and kept.
 *
 * A photo of a sign on a pole takes more than one try. The reader goes over the whole frame and a
 * box around the sign ([SignPreprocess.zoomBox]), each straightened and at two sizes, with three
 * ways to turn it into black and white, in both polarities (red and green signs are light on dark),
 * for a block of text and for scattered text, and then over the text blocks it finds in the frame.
 * It keeps the best by Tesseract's confidence and the words signs use, stops early on a sure one,
 * and says nothing rather than guess below [CONF_FLOOR].
 */
class SignReader(private val context: Context, private val http: OkHttpClient) {
    private class Read(val text: String, val conf: Int, val hits: Int) {
        val usable: Boolean get() = conf >= CONF_FLOOR || (hits >= 2 && conf >= 35)
    }

    /** The text on the sign in [photo], or null when there is none to trust, or no model to read it
     *  with. Blocking, some seconds: call it off the main thread. */
    fun read(photo: File): String? {
        if (!photo.exists()) return null
        val dir = File(context.filesDir, "ocr")
        if (!model(File(dir, "tessdata"))) return null
        return runCatching { gray(photo)?.let { search(it, dir) }?.takeIf(Read::usable)?.text }.getOrNull()
    }

    /** True once the model is in [dir]. It is checked before it is used, and a download that broke
     *  off leaves nothing behind. */
    private fun model(dir: File): Boolean {
        val file = File(dir, "$LANG.traineddata")
        if (file.exists()) return true
        val part = File(dir, file.name + ".part")
        return runCatching {
            dir.mkdirs()
            http.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { r ->
                check(r.isSuccessful)
                part.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
            }
            val sum = MessageDigest.getInstance("SHA-256").digest(part.readBytes()).joinToString("") { "%02x".format(it) }
            check(sum == MODEL_SHA256) { "model checksum" }
            part.renameTo(file)
        }.getOrDefault(false).also { if (!it) part.delete() }
    }

    private fun gray(photo: File): SignPreprocess.Gray? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(photo.absolutePath, size)
        var sample = 1
        while (size.outWidth / sample > MAX_SIDE_PX || size.outHeight / sample > MAX_SIDE_PX) sample *= 2
        val bmp = BitmapFactory.decodeFile(photo.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val upright = turned(bmp, photo)
        val argb = IntArray(upright.width * upright.height)
        upright.getPixels(argb, 0, upright.width, 0, 0, upright.width, upright.height)
        return SignPreprocess.fromArgb(argb, upright.width, upright.height).also { bmp.recycle(); upright.recycle() }
    }

    /** Cameras store a photo as the sensor saw it and note the turn beside it. */
    private fun turned(bmp: Bitmap, photo: File): Bitmap {
        val deg = when (android.media.ExifInterface(photo.absolutePath).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(deg) }, true)
    }

    private fun search(gray: SignPreprocess.Gray, dir: File): Read? {
        val api = TessBaseAPI()
        try {
            if (!api.init(dir.absolutePath, LANG)) return null
            var best: Read? = null
            var bestScore = -1.0
            // One pass; true when the best read is sure enough to stop.
            fun pass(img: SignPreprocess.Gray, mode: Int): Boolean {
                val bmp = Bitmap.createBitmap(img.w, img.h, Bitmap.Config.ARGB_8888)
                try {
                    bmp.setPixels(SignPreprocess.toArgb(img), 0, img.w, 0, 0, img.w, img.h)
                    api.clear()
                    api.setPageSegMode(mode)
                    api.setImage(bmp)
                    val text = api.getUTF8Text()?.trim()
                    if (text.isNullOrEmpty()) return false
                    val read = Read(text, api.meanConfidence(), hits(text))
                    // Sign words count only on a read Tesseract half believes, or noise with a
                    // word in it beats a clean read.
                    val score = read.conf + 3.0 * (if (read.conf >= 40) minOf(read.hits, 6) else 0)
                    if (score > bestScore) { bestScore = score; best = read }
                    return (best?.conf ?: 0) >= CONF_SURE
                } finally {
                    bmp.recycle()
                }
            }
            val crops = arrayListOf(gray)
            val box = SignPreprocess.zoomBox(gray)
            if ((box[2] - box[0]) * (box[3] - box[1]) < 0.95 * gray.w * gray.h) crops.add(SignPreprocess.crop(gray, box[0], box[1], box[2], box[3]))
            for (height in intArrayOf(800, 500)) for (crop in crops) {
                val img = SignPreprocess.scaleToHeight(straight(crop), height)
                val looks = arrayOf(
                    SignPreprocess.stretch(img),
                    SignPreprocess.binarize(img, SignPreprocess.otsuLevel(img)),
                    SignPreprocess.adaptive(img, maxOf(15, height / 16)),
                )
                for (look in looks) for (v in arrayOf(look, SignPreprocess.invert(look))) for (mode in MODES) if (pass(v, mode)) return best
            }
            // A small sign on a pole: the text blocks of the frame, in the polarity that found them.
            for (b in SignPreprocess.textBlocks(gray)) {
                val img = straight(SignPreprocess.scaleToHeight(SignPreprocess.crop(gray, b[0], b[1], b[2], b[3]), 600))
                for (look in arrayOf(SignPreprocess.stretch(img), SignPreprocess.adaptive(img, 37))) {
                    val v = if (b[4] == 1) look else SignPreprocess.invert(look)
                    for (mode in MODES) if (pass(v, mode)) return best
                }
            }
            return best
        } finally {
            runCatching { api.recycle() }
        }
    }

    private fun straight(g: SignPreprocess.Gray): SignPreprocess.Gray {
        val skew = SignPreprocess.skewDegrees(g)
        return if (kotlin.math.abs(skew) >= 1f) SignPreprocess.rotate(g, skew) else g
    }

    companion object {
        private const val LANG = "eng"

        /** The release tag, not a branch: the file behind it does not change. */
        private const val MODEL_URL = "https://github.com/tesseract-ocr/tessdata_fast/raw/4.1.0/eng.traineddata"
        private const val MODEL_SHA256 = "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
        private const val MAX_SIDE_PX = 1600
        private const val CONF_FLOOR = 50
        private const val CONF_SURE = 80
        private val MODES = intArrayOf(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)

        private val WORDS = (
            "PARKING PARK HOUR HOURS HR HRS MIN MINS MINUTE MINUTES NO STOPPING STANDING PERMIT ZONE TOW AWAY TOWED " +
                "EXCEPT ONLY PAY FREE LIMIT LOADING STREET CLEANING SNOW AM PM MON TUE WED THU FRI SAT SUN MONDAY FRIDAY " +
                "SATURDAY SUNDAY WEEKDAYS RESERVED METER METERS DAILY ANYTIME TIME ENFORCED HANDICAPPED RESIDENT VISITOR"
            ).split(" ").toSet()
        private val WORD = Regex("[A-Z]+")
        private val TIME = Regex("""\d\s*(?:A\.?M|P\.?M|H)\b|\d+\s*(?:HOUR|HR|MIN)""")

        /** How many words and times of a parking sign [text] holds: what tells a sign from leaves and bricks. */
        internal fun hits(text: String): Int {
            val t = text.uppercase()
            return WORD.findAll(t).map { it.value }.toSet().count { it in WORDS } + if (TIME.containsMatchIn(t)) 1 else 0
        }
    }
}
