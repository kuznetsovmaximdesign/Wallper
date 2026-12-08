package com.wallper.live.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Glass surface laid over live video. Inside a [GlassBackdropScope] the video renderer
 * draws real Liquid Glass under it (blur, refraction, a lit rim), so the surface itself
 * turns almost clear; elsewhere, or while the video has no picture yet, a smoky fill, a
 * top highlight and a hairline give the depth.
 *
 * [cornerRadius] must match [shape] (null: a pill).
 */
@Composable
fun GlassSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    cornerRadius: Dp? = null,
    tint: Color = Color(0xFF0C0C12),
    content: @Composable BoxScope.() -> Unit,
) {
    val live = LocalGlassBackdrop.current?.live == true
    val fill by animateFloatAsState(if (live) GlassTokens.LIVE_FILL else GlassTokens.FALLBACK_FILL, tween(GlassTokens.FADE_MS), label = "glassFill")
    Box(
        modifier = modifier
            .liquidGlass(cornerRadius)
            .clip(shape)
            .background(tint.copy(alpha = fill))
            .background(GlassTokens.highlight)
            .border(1.dp, GlassTokens.rim, shape),
        content = content,
    )
}

/** Shared look of every glass element. */
object GlassTokens {
    const val LIVE_FILL = 0.16f
    const val FALLBACK_FILL = 0.62f
    const val FADE_MS = 280

    /** Fill of a glass control: clear over live glass, smoky without it. */
    @Composable
    fun fill(base: Color, fallbackAlpha: Float = FALLBACK_FILL): Color {
        val live = LocalGlassBackdrop.current?.live == true
        val alpha by animateFloatAsState(if (live) LIVE_FILL else fallbackAlpha, tween(FADE_MS), label = "glassControlFill")
        return base.copy(alpha = alpha)
    }

    val highlight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.10f),
        0.35f to Color.White.copy(alpha = 0.02f),
        1f to Color.Transparent,
    )

    /** Hairline brighter at the top, where the light comes from. */
    val rim = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.30f),
        0.5f to Color.White.copy(alpha = 0.10f),
        1f to Color.White.copy(alpha = 0.06f),
    )
}
