package app.vela.ui.place

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified

/** Pinch zoom stops here; a zoom released below [PHOTO_ZOOM_SNAP] settles back to 1x. */
internal const val PHOTO_ZOOM_MAX = 5f
internal const val PHOTO_ZOOM_SNAP = 1.15f

/**
 * The photo as drawn at 1x: [image] (its pixel size) fitted inside [box] and centered, so a letterboxed photo
 * can only be panned across its own pixels, never into the black bars. An unknown image size falls back to the box.
 */
internal fun fittedPhotoSize(image: Size, box: Size): Size {
    if (!image.isSpecified || !box.isSpecified) return box
    if (!(image.width > 0f && image.height > 0f && box.width > 0f && box.height > 0f)) return box
    val f = minOf(box.width / image.width, box.height / image.height)
    return Size(image.width * f, image.height * f)
}

/**
 * The pan a zoomed photo may have: half of whatever the scaled photo overhangs the [box] on each axis. At 1x (or
 * a zoom still smaller than the box) the range is zero, so an unzoomed photo can never be dragged off center.
 */
internal fun clampPhotoOffset(offset: Offset, scale: Float, fitted: Size, box: Size): Offset {
    val maxX = ((fitted.width * scale - box.width) / 2f).coerceAtLeast(0f)
    val maxY = ((fitted.height * scale - box.height) / 2f).coerceAtLeast(0f)
    return Offset(if (maxX > 0f) offset.x.coerceIn(-maxX, maxX) else 0f, if (maxY > 0f) offset.y.coerceIn(-maxY, maxY) else 0f)
}

/** The pan after a pinch of [zoom] about [centroid] (relative to the box center) plus a finger drag of [pan]. */
internal fun zoomAbout(offset: Offset, centroid: Offset, zoom: Float, pan: Offset): Offset =
    (offset - centroid) * zoom + centroid + pan
