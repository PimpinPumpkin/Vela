package app.vela.web

import kotlinx.coroutines.CompletableDeferred

/**
 * Containment for a dead Chromium renderer.
 *
 * When the WebView's renderer process dies and no WebView in the app overrides
 * `onRenderProcessGone`, Chromium's terminator takes the whole app down ("Render process's crash
 * wasn't handled by all associated webviews, triggering application crash"). Every WebView the app
 * creates routes its `onRenderProcessGone` through here: destroy that view, return true (the
 * framework must never kill the app for a renderer death), and let the feature degrade through its
 * ordinary failure path (fetchers: empty payload, which reads as no result, so the sheet omits the
 * section; reviews panel: `onFail`, a toast and the panel closes).
 */
object WebRendererCrash {
    /** Always true: every renderer death is handled in the app, never by killing the process. */
    fun handled(): Boolean = true

    /**
     * Fail every in-flight scrape through the ordinary empty-payload path: each waiting request
     * completes with `""`, which every fetcher already reads as "no result" (null or an empty list),
     * so the next fetch builds a fresh view instead of waiting on the dead page until its timeout.
     * Returns how many were newly completed.
     *
     * Snapshot, then remove: `pending` is a `ConcurrentHashMap` in production, whose entry iterator
     * rejects `remove()`, while draining by key works on every map.
     */
    fun failAll(pending: MutableMap<String, CompletableDeferred<String>>): Int {
        var n = 0
        for (k in pending.keys.toList()) {
            val d = pending.remove(k) ?: continue
            if (d.complete("")) n++
        }
        return n
    }
}
