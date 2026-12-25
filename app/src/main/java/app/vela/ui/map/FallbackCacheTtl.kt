package app.vela.ui.map

import app.vela.core.placedata.FallbackDetails

/**
 * How long an answer from the other place sources is kept. One that only a single source gave is kept a minute: the
 * others may have been slow, and the next open asks again. One from two or more is kept 15 minutes.
 */
internal object FallbackCacheTtl {
    const val FULL_MS = 15 * 60_000L
    const val INCOMPLETE_MS = 60_000L

    fun ttlMs(fb: FallbackDetails): Long = if (fb.confidence.size >= 2) FULL_MS else INCOMPLETE_MS
}
