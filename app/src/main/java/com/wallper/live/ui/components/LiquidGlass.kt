package com.wallper.live.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.wallper.live.playback.GlassPanes

/**
 * Liquid Glass over live video. A SurfaceView cannot be blurred from Compose, so the
 * glass is drawn by the video renderer itself: every glass control reports where it is,
 * and each video underneath draws the part of the pane that covers it (a pane over two
 * pager pages is drawn half by each).
 */
class GlassBackdrop {

    internal data class Pane(val bounds: Rect, val radius: Float)
    private class Host(val view: LoopVideoView, var origin: Rect, var showing: Boolean)

    private val panes = LinkedHashMap<Int, Pane>()
    private val hosts = LinkedHashMap<LoopVideoView, Host>()
    private var nextId = 1

    /** True while a video picture is on screen under the glass (the controls can go clear). */
    var live by mutableStateOf(false)
        private set

    internal fun newId(): Int = nextId++

    internal fun setPane(id: Int, bounds: Rect, radius: Float) {
        val old = panes[id]
        if (old != null && old.bounds == bounds && old.radius == radius) return
        panes[id] = Pane(bounds, radius)
        push()
    }

    internal fun removePane(id: Int) {
        if (panes.remove(id) != null) push()
    }

    internal fun attach(view: LoopVideoView, origin: Rect) {
        val host = hosts[view]
        if (host == null) {
            hosts[view] = Host(view, origin, showing = false)
        } else {
            if (host.origin == origin) return
            host.origin = origin
        }
        push(view)
    }

    internal fun detach(view: LoopVideoView) {
        hosts.remove(view)?.let { view.renderer.glass.set(emptyList()) }
        live = hosts.values.any { it.showing }
    }

    /** Whether [view] shows a picture (glass over black would look grey). */
    internal fun showing(view: LoopVideoView, picture: Boolean) {
        hosts[view]?.showing = picture
        live = hosts.values.any { it.showing }
    }

    private fun push(only: LoopVideoView? = null) {
        for (host in hosts.values) {
            if (only != null && host.view !== only) continue
            host.view.renderer.glass.set(localPanes(panes, host.origin))
            host.view.requestRender()
        }
    }

    internal companion object {
        /** Panes over a video whose window bounds are [origin], in its GL pixels (origin bottom-left). */
        fun localPanes(panes: Map<Int, Pane>, origin: Rect): List<GlassPanes.Pane> = panes.mapNotNull { (id, pane) ->
            val b = pane.bounds
            if (!b.overlaps(origin)) return@mapNotNull null
            GlassPanes.Pane(
                id = id,
                left = b.left - origin.left,
                bottom = origin.height - (b.bottom - origin.top),
                right = b.right - origin.left,
                top = origin.height - (b.top - origin.top),
                radius = pane.radius,
            )
        }
    }
}

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/** Provides a [GlassBackdrop] to the videos and glass controls inside [content]. */
@Composable
fun GlassBackdropScope(content: @Composable () -> Unit) {
    val backdrop = remember { GlassBackdrop() }
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop, content = content)
}

/**
 * Marks this element as a Liquid Glass pane: the video under it is drawn through glass.
 * [cornerRadius] null means a pill (half the shorter side).
 */
fun Modifier.liquidGlass(cornerRadius: Dp?): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current ?: return@composed this
    val density = LocalDensity.current
    val id = remember(backdrop) { backdrop.newId() }
    DisposableEffect(backdrop, id) { onDispose { backdrop.removePane(id) } }
    onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        if (bounds.isEmpty || !coordinates.isAttached) {
            backdrop.removePane(id)
            return@onGloballyPositioned
        }
        val pill = minOf(bounds.width, bounds.height) / 2f
        val radius = cornerRadius?.let { with(density) { it.toPx() } }?.coerceAtMost(pill) ?: pill
        backdrop.setPane(id, bounds, radius)
    }
}

/** Registers a video view as glass host: it draws the panes that cover it. */
@Composable
internal fun Modifier.glassHost(view: LoopVideoView): Modifier {
    val backdrop = LocalGlassBackdrop.current ?: return this
    DisposableEffect(backdrop, view) { onDispose { backdrop.detach(view) } }
    return onGloballyPositioned { coordinates ->
        val p = coordinates.positionInWindow()
        val size = coordinates.size
        backdrop.attach(view, Rect(p.x, p.y, p.x + size.width, p.y + size.height))
    }
}
