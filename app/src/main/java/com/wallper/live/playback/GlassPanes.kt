package com.wallper.live.playback

/**
 * Glass panes the renderer draws over the video (Liquid Glass): rounded rectangles in
 * surface pixels with a GL origin (bottom-left). The UI sets the current panes from the
 * main thread; the GL thread reads a snapshot every frame.
 *
 * Panes fade in when they appear and fade out (at their last place) when they go, so
 * the glass follows the controls' own fade animations instead of popping.
 */
class GlassPanes(private val fadeNanos: Long = FADE_NANOS) {

    /** One pane as set by the UI. */
    data class Pane(
        val id: Int,
        val left: Float,
        val bottom: Float,
        val right: Float,
        val top: Float,
        val radius: Float,
    )

    /** One pane as drawn this frame. */
    class Drawn(var pane: Pane, var alpha: Float)

    private val lock = Any()
    private var target: List<Pane> = emptyList()
    private val drawn = LinkedHashMap<Int, Drawn>()
    private var lastNanos = 0L

    /** True while a pane is still fading in or out: keep frames coming. */
    var animating = false
        private set

    /** Main thread: the panes that should be visible now. */
    fun set(panes: List<Pane>) {
        synchronized(lock) { target = panes.take(MAX_PANES) }
    }

    /** GL thread: advances the fades and returns what to draw, back to front. */
    fun update(nowNanos: Long): Collection<Drawn> {
        val panes = synchronized(lock) { target }
        val dt = if (lastNanos == 0L) 0L else (nowNanos - lastNanos).coerceIn(0L, MAX_STEP_NANOS)
        lastNanos = nowNanos
        val step = if (fadeNanos <= 0L) 1f else dt.toFloat() / fadeNanos
        val present = HashSet<Int>(panes.size * 2)
        for (pane in panes) {
            present += pane.id
            val d = drawn.getOrPut(pane.id) { Drawn(pane, 0f) }
            d.pane = pane
            d.alpha = (d.alpha + step).coerceAtMost(1f)
        }
        val gone = drawn.values.iterator()
        while (gone.hasNext()) {
            val d = gone.next()
            if (d.pane.id in present) continue
            d.alpha -= step
            if (d.alpha <= 0f) gone.remove()
        }
        animating = drawn.values.any { it.alpha < 1f }
        return drawn.values
    }

    /** GL thread: the surface went away; start again without fades. */
    fun reset() {
        drawn.clear()
        lastNanos = 0L
        animating = false
    }

    companion object {
        const val MAX_PANES = 8
        const val FADE_NANOS = 180_000_000L

        /** A long pause between frames does not skip the fade. */
        const val MAX_STEP_NANOS = 40_000_000L
    }
}
