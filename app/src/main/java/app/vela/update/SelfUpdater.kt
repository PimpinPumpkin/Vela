package app.vela.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-app updater, the PipePipe/NewPipe pattern: check the newest GitHub release, offer it
 * when it's newer than this build, download the APK and hand it to the SYSTEM installer.
 * The OS enforces the update contract from there (same package + same signing key, user
 * confirms the install dialog), so this never sideloads anything the platform wouldn't
 * accept as an update of the installed app. Obtainium users can keep using Obtainium; the
 * launch check is a Settings toggle.
 *
 * Version scheme (see CI): release tag `v0.<minor>.<run>`; the run number is global and
 * monotonic across minor bumps, so the tag alone tells us if the release is newer. Everything
 * here compares on the LEGACY scale `2000 + run`. Builds from 2026-09-23 on carry the versionCode
 * `(2000 + run) * 10 + chip digit` (one APK per chip type, [ApkChoice]); [legacyCode] folds such a
 * code back to `2000 + run`, so the dismissed-update pref and the tag math never changed.
 * A release carries one APK for every chip type or a single all-in-one APK; [ApkChoice.pick]
 * takes the one for this phone.
 */
@Singleton
class SelfUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
) {
    data class UpdateInfo(
        val versionName: String,   // "0.2.213"
        val versionCode: Int,      // 2213
        val apkUrl: String,
        val sizeBytes: Long,
        val notes: String,
        // The file's SHA-256 as GitHub publishes it for every release asset ("digest"), hex.
        // Null when the release answer carries none; the size is checked either way.
        val sha256: String? = null,
        // The commit in the main repository the release was built from ([commitOf]).
        val commit: String? = null,
    )

    // The APK is ~80 MB — same no-call-timeout rule as every large download (the shared
    // client's 12 s scrape cap would abort the body mid-read, silently).
    private val downloadHttp: OkHttpClient = http.newBuilder()
        .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    companion object {
        /** Releases fetched for the cumulative What's-new notes, newest first; one request each. */
        const val HISTORY_MAX_RELEASES = 8

        const val CHANNEL_STABLE = "stable"
        const val CHANNEL_NIGHTLY = "nightly"
        const val CHANNEL_CANARY = "canary"

        /** The picked update channel, migrating the old boolean nightly toggle in place. */
        fun channel(prefs: android.content.SharedPreferences): String =
            prefs.getString("update_channel", null)
                ?: if (prefs.getBoolean("update_nightly", false)) CHANNEL_NIGHTLY else CHANNEL_STABLE
    }

    /** Newest release on [channel] if it's newer than this build, else null. Null on any error
     *  too (the check is best-effort; a launch must never block or complain about it).
     *  [UpdateCheck] decides which release each channel offers. */
    suspend fun check(installedVersionCode: Int, channel: String = CHANNEL_STABLE): UpdateInfo? = withContext(Dispatchers.IO) {
        val currentVersionCode = legacyCode(installedVersionCode)
        var requests = 0; var bytes = 0L
        val started = System.currentTimeMillis()
        fun getJson(url: String): String = http.newCall(
            Request.Builder().url(url).header("Accept", "application/vnd.github+json").build(),
        ).execute().use { r ->
            requests++
            if (!r.isSuccessful) error("HTTP ${r.code}")
            r.body!!.string().also { bytes += it.length }
        }
        runCatching {
            UpdateCheck(::getJson, android.os.Build.SUPPORTED_ABIS.toList()) { android.util.Log.d("VelaUpdate", it) }
                .pick(channel, currentVersionCode)
                .also { result ->
                    android.util.Log.d(
                        "VelaUpdate",
                        "check channel=$channel installed=$currentVersionCode -> " + (result?.let { "${it.versionName} (${it.versionCode})" } ?: "nothing newer") +
                            " requests=$requests bytes=$bytes in ${System.currentTimeMillis() - started} ms",
                    )
                }
        }.onFailure { android.util.Log.w("VelaUpdate", "check failed: $it") }.getOrNull()
    }

    /**
     * [info]'s APK in filesDir/updates/, downloading it only if a good copy is not already there.
     * 0..100 progress. Null on failure or when [active] flips false (user cancel).
     *
     * A finished download is KEPT until a newer one replaces it: the install prompt is Android's
     * and goes away when the screen locks or the app is left, and the file used to be deleted and
     * fetched again (about 110 MB) on the next tap. Now that tap goes straight to the prompt.
     * The file is checked before it is trusted, on download and on reuse: its size against the
     * release's, and its SHA-256 against the one GitHub publishes for the asset. A wrong file is
     * deleted; it never reaches the installer.
     */
    suspend fun download(info: UpdateInfo, active: () -> Boolean = { true }, onProgress: (Int) -> Unit): File? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "updates").apply { mkdirs() }
        val dest = File(dir, "vela-${info.versionCode}.apk")
        val part = File(dir, "vela-${info.versionCode}.apk.part")
        // One update on disk at a time: anything that is not this version's file is junk.
        dir.listFiles()?.forEach { if (it != dest) it.delete() }
        if (dest.exists()) {
            val why = ApkCheck.problem(dest, info.sizeBytes, info.sha256)
            if (why == null) {
                android.util.Log.i("VelaUpdate", "download: already here and checked (${dest.length()} bytes), not fetched again")
                onProgress(100)
                return@withContext dest
            }
            android.util.Log.i("VelaUpdate", "download: the copy on disk is not usable ($why), fetching again")
            dest.delete()
        }
        runCatching {
            downloadHttp.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val total = resp.body!!.contentLength().takeIf { it > 0 } ?: info.sizeBytes
                resp.body!!.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        var lastPct = -1
                        while (true) {
                            if (!active()) error("canceled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            if (total > 0) {
                                val pct = (100 * read / total).toInt()
                                if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                            }
                        }
                    }
                }
            }
            ApkCheck.problem(part, info.sizeBytes, info.sha256)?.let { error(it) }
            check(part.renameTo(dest)) { "could not keep the download" }
            android.util.Log.i("VelaUpdate", "download: ${dest.length()} bytes, " + if (info.sha256 != null) "checksum matches" else "no checksum published, size matches")
            dest
        }.getOrElse {
            android.util.Log.i("VelaUpdate", "download failed: ${it.message}")
            part.delete(); dest.delete(); null
        }
    }

    /** Hand [apk] to the system package installer (user confirms; OS verifies signature). Nothing
     *  comes back, so the code handed off is recorded and the next launch compares it with the
     *  build that runs ([KeepUpdating.didNotInstall]). */
    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        apkCode(apk.name)?.let { KeepUpdating.recordHandOff(context, it) }
    }
}

/** The legacy code in a downloaded update's file name, `vela-<code>.apk` ([SelfUpdater.download]). */
internal fun apkCode(name: String): Int? = APK_NAME.find(name)?.groupValues?.get(1)?.toIntOrNull()

private val APK_NAME = Regex("""^vela-(\d+)\.apk$""")

/** A GitHub compare status, read with the nightly as base and canary as head: true when the
 *  nightly holds canary's commit, false when canary has commits it lacks, null when unknown. */
internal fun compareHolds(status: String?): Boolean? = when (status) {
    "behind", "identical" -> true
    "ahead", "diverged" -> false
    else -> null
}

/**
 * The canary channel's offer. A nightly is cut from `main`, which can lack what is on canary,
 * and its run number is higher whenever it was cut after canary's last push: a Weblate merge or
 * the weekly stats commit moves `main`, and pull request runs count too. So the nightly wins only
 * when it is newer and [holds] says it has canary's commit. Anything unknown keeps canary. No
 * readable canary release offers nothing: a check during a canary publish (the old release is
 * deleted before the new one is made) must not move the phone to a nightly.
 */
internal fun canaryPick(
    canary: SelfUpdater.UpdateInfo?,
    nightly: SelfUpdater.UpdateInfo?,
    holds: (nightlyCommit: String, canaryCommit: String) -> Boolean?,
): SelfUpdater.UpdateInfo? {
    if (canary == null) return null
    if (nightly == null || nightly.versionCode <= canary.versionCode) return canary
    val n = nightly.commit ?: return canary
    val c = canary.commit ?: return canary
    return if (holds(n, c) == true) nightly else canary
}

/** The notes to show for [picked] (issue #330): every release in [history] with a code above
 *  [currentVersionCode] and at or below the picked one, newest first, each under its version,
 *  when there are at least two; else the picked release's own notes. */
internal fun cumulativeNotes(history: List<Pair<SelfUpdater.UpdateInfo, String>>, currentVersionCode: Int, picked: SelfUpdater.UpdateInfo): String {
    val between = history
        .filter { (info, _) -> info.versionCode > currentVersionCode && info.versionCode <= picked.versionCode }
        .distinctBy { it.first.versionCode }
        .sortedByDescending { it.first.versionCode }
    if (between.size < 2) return picked.notes
    return between.joinToString("\n\n") { (info, body) -> "${info.versionName}\n\n${body.trim()}" }
}
