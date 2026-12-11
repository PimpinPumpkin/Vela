package app.vela.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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
        // The commit the release was built from (its `target_commitish` when that is a SHA).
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
     *  stable = releases/latest; nightly = highest-code v0.* prerelease; canary = the rolling
     *  fixed-tag `canary` release (versionCode read from its notes, since the tag never
     *  changes), or the newest nightly when that is ahead and holds canary's commit
     *  ([canaryPick]). */
    suspend fun check(installedVersionCode: Int, channel: String = CHANNEL_STABLE): UpdateInfo? = withContext(Dispatchers.IO) {
        val currentVersionCode = legacyCode(installedVersionCode)
        runCatching {
            fun releaseToInfo(o: JSONObject): UpdateInfo? {
                val tag = o.getString("tag_name") // v0.<minor>.<run>
                // Parse the RUN, not a hardcoded minor: the line moved 0.2 -> 0.3 once already and a
                // prefix-pinned parse would have silently stopped updating anyone on the old parse.
                val run = Regex("""^v0\.\d+\.(\d+)$""").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
                val code = 2000 + run
                val apk = pickApk(o.getJSONArray("assets")) ?: return null
                return UpdateInfo(tag.removePrefix("v"), code, apk.getString("browser_download_url"), apk.optLong("size"), o.optString("body"), ApkCheck.digestOf(apk.optString("digest")), commitOf(o))
            }
            var requests = 0; var bytes = 0L
            val started = System.currentTimeMillis()
            fun getJson(url: String): String = http.newCall(
                Request.Builder().url(url).header("Accept", "application/vnd.github+json").build(),
            ).execute().use { r ->
                requests++
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body!!.string().also { bytes += it.length }
            }
            fun logCheck(result: UpdateInfo?) = android.util.Log.d(
                "VelaUpdate",
                "check channel=$channel installed=$currentVersionCode -> " + (result?.let { "${it.versionName} (${it.versionCode})" } ?: "nothing newer") +
                    " requests=$requests bytes=$bytes in ${System.currentTimeMillis() - started} ms",
            )
            // The rolling canary release: the tag is always "canary", so the version comes from
            // the versionName/versionCode lines CI writes into the release notes each push.
            fun canaryInfo(): UpdateInfo? = runCatching {
                val o = JSONObject(getJson(app.vela.core.config.VelaLinks.api("/releases/tags/canary")))
                val body = o.optString("body")
                val code = Regex("""versionCode:\s*(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull()?.let(::legacyCode) ?: return null
                val name = Regex("""versionName:\s*(\S+)""").find(body)?.groupValues?.get(1) ?: "canary"
                val apk = pickApk(o.getJSONArray("assets")) ?: return null
                UpdateInfo(name, code, apk.getString("browser_download_url"), apk.optLong("size"), body, ApkCheck.digestOf(apk.optString("digest")), commitOf(o))
            }.getOrNull()
            // THE RELEASES LIST IS NEVER FETCHED (2026-09-22). The repository's data releases
            // (obf-regions, places-overlays, basemap-tiles, road-features) each list ~450 assets,
            // about 780 KB of JSON apiece, and since the world bakes they sort into the top of the
            // list: one check pulled 4 to 9 MB over cellular and parsed it with org.json on the
            // phone, which is what "checking for updates is slow" was. The app-release TAGS come
            // from the refs endpoint instead (~200 KB for 550 tags, no bodies, no assets) and a
            // release is fetched one tag at a time (~15 KB each), at most a dozen per check.
            // Fetched once per check, and only by the paths that need it.
            val appTags: List<Pair<Int, String>> by lazy {
                runCatching {
                    val arr = JSONArray(getJson(app.vela.core.config.VelaLinks.api("/git/matching-refs/tags/v0.")))
                    appReleaseTags((0 until arr.length()).map { arr.getJSONObject(it).optString("ref") })
                }.getOrDefault(emptyList())
            }
            fun releaseForTag(tag: String): JSONObject? = runCatching {
                JSONObject(getJson(app.vela.core.config.VelaLinks.api("/releases/tags/$tag")))
            }.getOrNull()
            fun nightlyInfo(): UpdateInfo? {
                // The newest app tag that has a published, non-draft release (a nightly, or a stable
                // that was a nightly): the highest run is the newest either way.
                for ((_, tag) in appTags.take(3)) {
                    val o = releaseForTag(tag) ?: continue
                    if (o.optBoolean("draft")) continue
                    return releaseToInfo(o) ?: continue
                }
                return null
            }
            // Does the nightly built from [nightlyCommit] hold [canaryCommit]? Compared with the
            // nightly as base, a canary it holds is "behind" or "identical". Page 2 of one commit
            // per page leaves out the file list: about 10 KB either way, where page 1 of a canary
            // ahead of main carried its whole diff (450 KB measured).
            fun nightlyHolds(nightlyCommit: String, canaryCommit: String): Boolean? = runCatching {
                compareHolds(JSONObject(getJson(app.vela.core.config.VelaLinks.api("/compare/$nightlyCommit...$canaryCommit?per_page=1&page=2"))).optString("status"))
            }.getOrNull().also { android.util.Log.d("VelaUpdate", "nightly ${nightlyCommit.take(9)} holds canary ${canaryCommit.take(9)}: $it") }
            val candidate = when (channel) {
                CHANNEL_CANARY -> canaryPick(canaryInfo(), nightlyInfo(), ::nightlyHolds)
                CHANNEL_NIGHTLY -> nightlyInfo()
                else -> releaseToInfo(JSONObject(getJson(app.vela.core.config.VelaLinks.api("/releases/latest"))))
            }
            val picked = candidate?.takeIf { it.versionCode > currentVersionCode } ?: run { logCheck(null); return@runCatching null }
            // Every release between the one installed and the one offered, newest first (issue
            // #330): a phone that skipped a few releases gets their notes too, not just the
            // last. Canary's rolling tag carries its own list already, and a failure here
            // falls back to the single release's notes.
            if (channel == CHANNEL_CANARY) { logCheck(picked); return@runCatching picked }
            // The releases between the installed and the offered one, one small fetch each,
            // capped so a phone many releases behind does not spend its API allowance.
            val history = runCatching {
                appTags
                    .filter { (run, _) -> 2000 + run in (currentVersionCode + 1)..picked.versionCode }
                    .take(HISTORY_MAX_RELEASES)
                    .mapNotNull { (_, tag) -> releaseForTag(tag) }
                    .filterNot { it.optBoolean("draft") }
                    .filter { it.optBoolean("prerelease") == (channel != CHANNEL_STABLE) }
                    .mapNotNull { o -> releaseToInfo(o)?.let { it to o.optString("body") } }
            }.getOrDefault(emptyList())
            picked.copy(notes = cumulativeNotes(history, currentVersionCode, picked)).also { logCheck(it) }
        }.onFailure { android.util.Log.w("VelaUpdate", "check failed: $it") }.getOrNull()
    }


    /** The release asset for this phone's chip type, else the all-in-one APK. */
    private fun pickApk(assets: JSONArray): JSONObject? {
        val all = (0 until assets.length()).map { assets.getJSONObject(it) }
        val name = ApkChoice.pick(all.map { it.getString("name") }, android.os.Build.SUPPORTED_ABIS.toList()) ?: return null
        return all.first { it.getString("name") == name }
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

/** The notes to show for [picked] (issue #330): every release in [history] with a code above
 *  [currentVersionCode] and at or below the picked one, newest first, each under its version,
 *  when there are at least two; else the picked release's own notes. */
/** A release's commit: `target_commitish` when it is a full SHA (CI creates every app release
 *  with `--target $GITHUB_SHA`), else null. */
internal fun commitOf(release: JSONObject): String? =
    release.optString("target_commitish").takeIf { SHA.matches(it) }

private val SHA = Regex("^[0-9a-f]{40}$")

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

internal fun cumulativeNotes(history: List<Pair<SelfUpdater.UpdateInfo, String>>, currentVersionCode: Int, picked: SelfUpdater.UpdateInfo): String {
    val between = history
        .filter { (info, _) -> info.versionCode > currentVersionCode && info.versionCode <= picked.versionCode }
        .distinctBy { it.first.versionCode }
        .sortedByDescending { it.first.versionCode }
    if (between.size < 2) return picked.notes
    return between.joinToString("\n\n") { (info, body) -> "${info.versionName}\n\n${body.trim()}" }
}
