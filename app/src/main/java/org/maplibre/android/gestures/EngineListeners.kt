package org.maplibre.android.gestures

/**
 * The listeners MapLibre put on its own gesture detectors, so that [app.vela.ui.map.MapTwoFingers] can wrap them instead of
 * rewriting them. The detectors keep them in a protected field with no getter: only this package reads it.
 */
internal fun AndroidGesturesManager.engineMoves(): MoveGestureDetector.OnMoveGestureListener = moveGestureDetector.listener

internal fun AndroidGesturesManager.engineTwoFingerTaps(): MultiFingerTapGestureDetector.OnMultiFingerTapGestureListener = multiFingerTapGestureDetector.listener

internal fun AndroidGesturesManager.engineScales(): StandardScaleGestureDetector.StandardOnScaleGestureListener = standardScaleGestureDetector.listener

internal fun AndroidGesturesManager.engineRotates(): RotateGestureDetector.OnRotateGestureListener = rotateGestureDetector.listener

internal fun AndroidGesturesManager.engineShoves(): ShoveGestureDetector.OnShoveGestureListener = shoveGestureDetector.listener
