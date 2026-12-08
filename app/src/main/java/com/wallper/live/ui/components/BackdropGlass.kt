package com.wallper.live.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Backdrop for Compose glass (the gallery's floating toolbar): the content under the
 * glass is recorded once into a layer and drawn again, blurred, behind the glass. The
 * recorded layer references the live content (cards, playing previews), so the glass
 * follows scrolling and video without re-recording.
 */
@Stable
class LayerBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberLayerBackdrop(): LayerBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LayerBackdrop(layer) }
}

/** The content that glass elements may show, blurred, through themselves. */
fun Modifier.backdropSource(backdrop: LayerBackdrop): Modifier =
    onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        }

/**
 * A pill of frosted, vibrant glass showing [backdrop] behind this element. [base] is the
 * page colour under the backdrop content; [tint] keeps labels legible. Before Android 12
 * there is no blur, so the pill is a solid [fallback].
 */
@Composable
fun Modifier.backdropGlass(
    backdrop: LayerBackdrop,
    base: Color,
    tint: Color,
    fallback: Color,
    blur: Dp = 22.dp,
): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return background(fallback, CircleShape)
    val glass = rememberGraphicsLayer()
    val blurPx = with(LocalDensity.current) { blur.toPx() }
    val effect = remember(blurPx) { vibrantBlur(blurPx) }
    val position = remember { PositionHolder() }
    return onGloballyPositioned { position.value = it.positionInRoot() }
        .drawBehind {
            val radius = CornerRadius(size.minDimension / 2f)
            glass.renderEffect = effect
            glass.setRoundRectOutline(Offset.Zero, size, radius.x)
            glass.clip = true
            glass.record {
                drawRect(base)
                val shift = backdrop.origin - position.value
                translate(shift.x, shift.y) { drawLayer(backdrop.layer) }
            }
            drawLayer(glass)
            drawRoundRect(tint, cornerRadius = radius)
        }
}

@Stable
private class PositionHolder {
    var value by mutableStateOf(Offset.Zero)
}

/** Blur, then a saturation lift: vibrancy, so the glass picks up the colour beneath it. */
@RequiresApi(Build.VERSION_CODES.S)
private fun vibrantBlur(radius: Float): androidx.compose.ui.graphics.RenderEffect {
    val saturation = ColorMatrix().apply { setSaturation(VIBRANCY) }
    val blurred = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
    return RenderEffect.createChainEffect(
        RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(saturation)),
        blurred,
    ).asComposeRenderEffect()
}

private const val VIBRANCY = 1.5f
