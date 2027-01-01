package app.vela.core.net

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** ETag cache for regional map, road and camera manifests. Concurrent reads share a request. */
object Manifests {
    /** [checked] is false when the map used a stale copy while refreshing it. */
    class Read(val text: String, val checked: Boolean)

    @Volatile var dir: File? = null
    private const val FRESH_MS = 60_000L
    private const val RECHECK_MS = 60L * 60 * 1000
    private const val OLD_MAX_MS = 30L * 24 * 3600 * 1000
    private const val MAX_BYTES = 2_000_000 // Exclude the 25 MB download-only grid.
    private val locks = ConcurrentHashMap<String, Any>()

    /** Only map rendering opts into [mayBeOld]. Downloads and update checks wait for fresh data. */
    fun read(http: OkHttpClient, url: String, mayBeOld: Boolean = false, agent: String? = null, now: () -> Long = System::currentTimeMillis): Read {
        val file = fileOf(url) ?: return Read(http.newCall(request(url, null, agent)).execute().use(::body), true)
        if (mayBeOld) kept(file)?.let { k ->
            val age = now() - k.checkedAt
            if (age in 0..OLD_MAX_MS) {
                val cached = Read(k.text, age <= RECHECK_MS)
                if (!cached.checked) recheck(http, url, file, k, agent, now)
                return cached
            }
        }
        synchronized(locks.getOrPut(url) { Any() }) {
            val k = kept(file)
            if (k != null && now() - k.checkedAt in 0..FRESH_MS) return Read(k.text, true)
            return Read(http.newCall(request(url, k?.tag, agent)).execute().use { settle(it, file, k, now) }, true)
        }
    }

    private fun recheck(http: OkHttpClient, url: String, file: File, cached: Kept, agent: String?, now: () -> Long) {
        val key = "recheck $url"
        if (locks.putIfAbsent(key, Any()) != null) return
        // Another reader may have refreshed the file since we opened it.
        if (file.lastModified() != cached.checkedAt) { locks.remove(key); return }
        val tag = cached.tag
        http.newCall(request(url, tag, agent)).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { locks.remove(key) }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    synchronized(locks.getOrPut(url) { Any() }) {
                        // A download may already have replaced this copy.
                        val current = kept(file)
                        if (current?.tag == tag) runCatching { settle(it, file, current, now) }
                    }
                }
                locks.remove(key)
            }
        })
    }

    private fun request(url: String, tag: String?, agent: String?) = Request.Builder().url(url).apply {
        if (tag != null) header("If-None-Match", tag)
        if (agent != null) header("User-Agent", agent)
    }.build()

    private fun body(r: Response): String {
        if (!r.isSuccessful) error("HTTP ${r.code}")
        return r.body.string()
    }

    private fun settle(r: Response, file: File, had: Kept?, now: () -> Long): String {
        if (r.code == 304 && had != null) {
            file.setLastModified(now())
            return had.text
        }
        val text = body(r)
        val tag = r.header("ETag")
        if (tag.isNullOrBlank() || '\n' in tag || text.length > MAX_BYTES) file.delete() else runCatching {
            file.parentFile?.mkdirs()
            app.vela.core.util.AtomicFiles.writeText(file, "$tag\n$text")
            file.setLastModified(now())
        }
        return text
    }

    private class Kept(val tag: String, val text: String, val checkedAt: Long)

    // A concurrent rename must not pair the old tag with a new body.
    private fun kept(file: File): Kept? = runCatching {
        val checkedAt = file.lastModified()
        file.bufferedReader().use { Kept(it.readLine() ?: return null, it.readText(), checkedAt) }
    }.getOrNull()

    private fun fileOf(url: String): File? = dir?.let { folder ->
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        File(folder, sha.take(12).joinToString("") { "%02x".format(it) })
    }
}
