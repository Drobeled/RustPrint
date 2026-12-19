package com.rustprint.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.rustprint.engine.FitMode
import com.rustprint.engine.LayoutResult
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SNAP_THRESHOLD_MM = 3.0

@Composable
fun A4PreviewCanvas(
    bitmap: Bitmap?,
    layout: LayoutResult?,
    fitMode: FitMode,
    cropOffsetX: Float,
    cropOffsetY: Float,
    nonPrintableMarginMm: Float,
    drawCropMarks: Boolean,
    drawCalibrationRuler: Boolean,
    calibrationScale: Float,
    allowBleedClip: Boolean,
    onPositionDragged: (xMm: Double, yMm: Double) -> Unit,
    modifier: Modifier = Modifier
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var isDraggingPhoto by remember { mutableStateOf(false) }
    var snapGuideXMm by remember { mutableStateOf<Double?>(null) }
    var snapGuideYMm by remember { mutableStateOf<Double?>(null) }
    var dragAccumXMm by remember { mutableStateOf(0.0) }
    var dragAccumYMm by remember { mutableStateOf(0.0) }
    var lastPxPerMm by remember { mutableFloatStateOf(1f) }

    val haptic = LocalHapticFeedback.current
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }

    val latestLayout by rememberUpdatedState(layout)
    val latestMargin by rememberUpdatedState(nonPrintableMarginMm)
    val latestZoom by rememberUpdatedState(zoom)
    val latestOnDrag by rememberUpdatedState(onPositionDragged)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(350.dp)
            .clip(RoundedCornerShape(16.dp)),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        tonalElevation = 1.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Pinch-to-zoom & pan when zoomed (normal touches never move the photo)
                .pointerInput(Unit) {
                    detectTransformGestures { _, gesturePan, gestureZoom, _ ->
                        if (isDraggingPhoto) return@detectTransformGestures
                        val newZoom = (zoom * gestureZoom).coerceIn(1f, 4f)
                        zoom = newZoom
                        pan = if (newZoom <= 1.01f) {
                            Offset.Zero
                        } else {
                            Offset(
                                x = (pan.x + gesturePan.x).coerceIn(-600f, 600f),
                                y = (pan.y + gesturePan.y).coerceIn(-600f, 600f)
                            )
                        }
                    }
                }
                // Long-press to grab & drag photo with magnetic snapping (~3 mm)
                .pointerInput(bitmap != null) {
                    if (bitmap == null) return@pointerInput
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            val cur = latestLayout ?: return@detectDragGesturesAfterLongPress
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isDraggingPhoto = true
                            dragAccumXMm = cur.placedXMm
                            dragAccumYMm = cur.placedYMm
                            snapGuideXMm = null
                            snapGuideYMm = null
                        },
                        onDragEnd = {
                            isDraggingPhoto = false
                            snapGuideXMm = null
                            snapGuideYMm = null
                        },
                        onDragCancel = {
                            isDraggingPhoto = false
                            snapGuideXMm = null
                            snapGuideYMm = null
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val cur = latestLayout ?: return@detectDragGesturesAfterLongPress
                            val scale = (lastPxPerMm * latestZoom).coerceAtLeast(0.1f)
                            dragAccumXMm += (dragAmount.x / scale).toDouble()
                            dragAccumYMm += (dragAmount.y / scale).toDouble()

                            val pageW = cur.pageWidthMm
                            val pageH = cur.pageHeightMm
                            val imgW = cur.placedWidthMm
                            val imgH = cur.placedHeightMm
                            val margin = latestMargin.toDouble()

                            // Magnetic snap candidates on X: center, left/right safe margin, left/right page edge
                            var snappedX = dragAccumXMm
                            var guideX: Double? = null
                            val centerX = (pageW - imgW) * 0.5
                            val xTargets = listOf(
                                centerX to (pageW * 0.5),
                                margin to margin,
                                (pageW - margin - imgW) to (pageW - margin),
                                0.0 to 0.0,
                                (pageW - imgW) to pageW
                            )
                            for ((candidatePos, guideLine) in xTargets) {
                                if (abs(dragAccumXMm - candidatePos) <= SNAP_THRESHOLD_MM) {
                                    snappedX = candidatePos
                                    guideX = guideLine
                                    break
                                }
                            }

                            // Magnetic snap candidates on Y: center, top/bottom safe margin, top/bottom page edge
                            var snappedY = dragAccumYMm
                            var guideY: Double? = null
                            val centerY = (pageH - imgH) * 0.5
                            val yTargets = listOf(
                                centerY to (pageH * 0.5),
                                margin to margin,
                                (pageH - margin - imgH) to (pageH - margin),
                                0.0 to 0.0,
                                (pageH - imgH) to pageH
                            )
                            for ((candidatePos, guideLine) in yTargets) {
                                if (abs(dragAccumYMm - candidatePos) <= SNAP_THRESHOLD_MM) {
                                    snappedY = candidatePos
                                    guideY = guideLine
                                    break
                                }
                            }

                            snapGuideXMm = guideX
                            snapGuideYMm = guideY
                            latestOnDrag(snappedX, snappedY)
                        }
                    )
                }
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
                    .graphicsLayer(
                        scaleX = zoom,
                        scaleY = zoom,
                        translationX = pan.x,
                        translationY = pan.y
                    )
            ) {
                val pageWmm = (layout?.pageWidthMm ?: 210.0).toFloat()
                val pageHmm = (layout?.pageHeightMm ?: 297.0).toFloat()

                val pxPerMm = minOf(size.width / pageWmm, size.height / pageHmm)
                lastPxPerMm = pxPerMm
                val sheetW = pageWmm * pxPerMm
                val sheetH = pageHmm * pxPerMm
                val sheetLeft = (size.width - sheetW) / 2f
                val sheetTop = (size.height - sheetH) / 2f

                // Drop shadow
                drawRect(
                    color = Color.Black.copy(alpha = 0.14f),
                    topLeft = Offset(sheetLeft + 4f, sheetTop + 6f),
                    size = Size(sheetW, sheetH)
                )

                // White A4 sheet
                drawRect(
                    color = Color.White,
                    topLeft = Offset(sheetLeft, sheetTop),
                    size = Size(sheetW, sheetH)
                )

                // Non-printable margin zone (dashed orange/gray)
                if (nonPrintableMarginMm > 0f) {
                    val mPx = nonPrintableMarginMm * pxPerMm
                    val marginColor = if (layout?.entersNonPrintableZone == true) {
                        Color(0xFFE65100)
                    } else {
                        Color(0xFF9E9E9E)
                    }
                    drawRect(
                        color = marginColor,
                        topLeft = Offset(sheetLeft + mPx, sheetTop + mPx),
                        size = Size((sheetW - 2 * mPx).coerceAtLeast(0f), (sheetH - 2 * mPx).coerceAtLeast(0f)),
                        style = Stroke(
                            width = 1.5f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                        )
                    )
                }

                // Draw placed photo
                if (layout != null && layout.placedWidthMm > 0.0 && layout.placedHeightMm > 0.0) {
                    val imgLeft = sheetLeft + layout.placedXMm.toFloat() * pxPerMm
                    val imgTop = sheetTop + layout.placedYMm.toFloat() * pxPerMm
                    val imgW = layout.placedWidthMm.toFloat() * pxPerMm
                    val imgH = layout.placedHeightMm.toFloat() * pxPerMm

                    val srcRectPair = if (imageBitmap != null) {
                        val srcW = imageBitmap.width
                        val srcH = imageBitmap.height
                        if (fitMode == FitMode.CROP && srcW > 0 && srcH > 0) {
                            val srcAspect = srcW.toFloat() / srcH.toFloat()
                            val dstAspect = (layout.targetWidthMm / layout.targetHeightMm).toFloat()
                            if (abs(srcAspect - dstAspect) < 1e-4f) {
                                IntOffset.Zero to IntSize(srcW, srcH)
                            } else if (srcAspect > dstAspect) {
                                val cropW = (srcH * dstAspect).roundToInt().coerceIn(1, srcW)
                                val maxShift = (srcW - cropW).toFloat()
                                val norm = (cropOffsetX.coerceIn(-1f, 1f) + 1f) * 0.5f
                                IntOffset((maxShift * norm).roundToInt(), 0) to IntSize(cropW, srcH)
                            } else {
                                val cropH = (srcW / dstAspect).roundToInt().coerceIn(1, srcH)
                                val maxShift = (srcH - cropH).toFloat()
                                val norm = (cropOffsetY.coerceIn(-1f, 1f) + 1f) * 0.5f
                                IntOffset(0, (maxShift * norm).roundToInt()) to IntSize(srcW, cropH)
                            }
                        } else {
                            IntOffset.Zero to IntSize(srcW, srcH)
                        }
                    } else null

                    // 1) Semi-transparent ghost outside A4 sheet when image extends beyond page edges
                    if (layout.exceedsPageBounds && imageBitmap != null && srcRectPair != null) {
                        drawImage(
                            image = imageBitmap,
                            srcOffset = srcRectPair.first,
                            srcSize = srcRectPair.second,
                            dstOffset = IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()),
                            dstSize = IntSize(imgW.roundToInt().coerceAtLeast(1), imgH.roundToInt().coerceAtLeast(1)),
                            alpha = 0.32f
                        )
                    }

                    // 2) Full-opacity image, crop marks & ruler clipped strictly to the A4 sheet
                    clipRect(
                        left = sheetLeft,
                        top = sheetTop,
                        right = sheetLeft + sheetW,
                        bottom = sheetTop + sheetH
                    ) {
                        if (imageBitmap != null && srcRectPair != null) {
                            drawImage(
                                image = imageBitmap,
                                srcOffset = srcRectPair.first,
                                srcSize = srcRectPair.second,
                                dstOffset = IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()),
                                dstSize = IntSize(imgW.roundToInt().coerceAtLeast(1), imgH.roundToInt().coerceAtLeast(1))
                            )
                        } else {
                            drawRect(
                                color = Color(0xFFD0E7FA),
                                topLeft = Offset(imgLeft, imgTop),
                                size = Size(imgW, imgH)
                            )
                        }

                        // Preview crop marks
                        if (drawCropMarks && layout.valid) {
                            val gap = 1.5f * pxPerMm
                            val len = 5.0f * pxPerMm
                            val markColor = Color(0xFF212121)
                            val strokeW = 1.2f
                            val l = imgLeft
                            val r = imgLeft + imgW
                            val t = imgTop
                            val b = imgTop + imgH
                            drawLine(markColor, Offset(l - gap - len, t), Offset(l - gap, t), strokeW)
                            drawLine(markColor, Offset(l, t - gap - len), Offset(l, t - gap), strokeW)
                            drawLine(markColor, Offset(r + gap, t), Offset(r + gap + len, t), strokeW)
                            drawLine(markColor, Offset(r, t - gap - len), Offset(r, t - gap), strokeW)
                            drawLine(markColor, Offset(l - gap - len, b), Offset(l - gap, b), strokeW)
                            drawLine(markColor, Offset(l, b + gap), Offset(l, b + gap + len), strokeW)
                            drawLine(markColor, Offset(r + gap, b), Offset(r + gap + len, b), strokeW)
                            drawLine(markColor, Offset(r, b + gap), Offset(r, b + gap + len), strokeW)
                        }

                        // Preview 50 mm calibration ruler
                        if (drawCalibrationRuler) {
                            val rulerLenPx = 50f * calibrationScale * pxPerMm
                            val marginPx = 8f * pxPerMm
                            val tickLarge = 2.5f * pxPerMm
                            val tickSmall = 1.2f * pxPerMm
                            val bottomFree = (sheetTop + sheetH) - (imgTop + imgH)
                            val topFree = imgTop - sheetTop
                            val yBase = if (bottomFree >= 14f * pxPerMm || bottomFree >= topFree) {
                                sheetTop + sheetH - marginPx
                            } else {
                                sheetTop + marginPx + tickLarge
                            }
                            val xStart = sheetLeft + (sheetW - rulerLenPx) / 2f
                            val rulerColor = Color(0xFF333333)
                            drawLine(rulerColor, Offset(xStart, yBase), Offset(xStart + rulerLenPx, yBase), 1.4f)
                            for (i in 0..5) {
                                val tx = xStart + rulerLenPx * i / 5f
                                val th = if (i == 0 || i == 5) tickLarge else tickSmall
                                drawLine(rulerColor, Offset(tx, yBase), Offset(tx, yBase - th), 1.2f)
                            }
                        }
                    }

                    // Magnetic snap guide lines while dragging
                    if (isDraggingPhoto) {
                        val guideColor = Color(0xFF00BCD4)
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                        snapGuideXMm?.let { gx ->
                            val xPx = sheetLeft + gx.toFloat() * pxPerMm
                            drawLine(
                                color = guideColor,
                                start = Offset(xPx, sheetTop),
                                end = Offset(xPx, sheetTop + sheetH),
                                strokeWidth = 2f,
                                pathEffect = dashEffect
                            )
                        }
                        snapGuideYMm?.let { gy ->
                            val yPx = sheetTop + gy.toFloat() * pxPerMm
                            drawLine(
                                color = guideColor,
                                start = Offset(sheetLeft, yPx),
                                end = Offset(sheetLeft + sheetW, yPx),
                                strokeWidth = 2f,
                                pathEffect = dashEffect
                            )
                        }
                    }

                    // Image border
                    val borderColor = when {
                        isDraggingPhoto -> Color(0xFF00BCD4)
                        layout.exceedsPageBounds && !allowBleedClip -> Color(0xFFD32F2F)
                        layout.exceedsPageBounds && allowBleedClip -> Color(0xFFFF9800)
                        else -> Color(0xFF1B5E8A)
                    }
                    drawRect(
                        color = borderColor,
                        topLeft = Offset(imgLeft, imgTop),
                        size = Size(imgW, imgH),
                        style = Stroke(width = if (isDraggingPhoto || layout.exceedsPageBounds) 2.8f else 1.5f)
                    )
                }

                // Sheet outer border
                val sheetBorderColor = when {
                    layout?.exceedsPageBounds == true && !allowBleedClip -> Color(0xFFD32F2F)
                    layout?.exceedsPageBounds == true && allowBleedClip -> Color(0xFFFF9800)
                    else -> Color(0xFFBDBDBD)
                }
                drawRect(
                    color = sheetBorderColor,
                    topLeft = Offset(sheetLeft, sheetTop),
                    size = Size(sheetW, sheetH),
                    style = Stroke(width = if (layout?.exceedsPageBounds == true) 2.5f else 1.5f)
                )
            }

            if (bitmap == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "Выберите фото для предпросмотра на A4",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (isDraggingPhoto) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .background(Color(0xFF006064).copy(alpha = 0.9f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Перетаскивание (магнит к центру и полям)",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                        .background(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "Удерживайте фото для перемещения • щипок для зума",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Zoom reset button
            if (zoom > 1.02f) {
                FilledTonalIconButton(
                    onClick = {
                        zoom = 1f
                        pan = Offset.Zero
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Icon(Icons.Default.CenterFocusStrong, contentDescription = "Сбросить масштаб")
                }
            }
        }
    }
}
