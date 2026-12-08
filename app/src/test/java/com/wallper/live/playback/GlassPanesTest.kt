package com.wallper.live.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Glass panes fade with the controls instead of popping, and never pile up. */
class GlassPanesTest {

    private var now = 1_000_000_000L
    private val pane = GlassPanes.Pane(id = 1, left = 10f, bottom = 20f, right = 110f, top = 70f, radius = 25f)

    private fun GlassPanes.frame(ms: Long = 16): Collection<GlassPanes.Drawn> {
        now += ms * 1_000_000L
        return update(now)
    }

    @Test
    fun newPaneFadesInThenSettles() {
        val glass = GlassPanes()
        glass.set(listOf(pane))
        val first = glass.frame().single()
        assertTrue(first.alpha < 1f)
        assertTrue(glass.animating)
        repeat(20) { glass.frame() }
        assertEquals(1f, glass.frame().single().alpha, 0f)
        assertFalse(glass.animating)
    }

    @Test
    fun removedPaneFadesOutAtItsLastPlace() {
        val glass = GlassPanes()
        glass.set(listOf(pane))
        repeat(20) { glass.frame() }
        glass.set(emptyList())
        val fading = glass.frame().single()
        assertEquals(pane, fading.pane)
        assertTrue(fading.alpha in 0f..1f && fading.alpha < 1f)
        repeat(20) { glass.frame() }
        assertTrue(glass.frame().isEmpty())
        assertFalse(glass.animating)
    }

    @Test
    fun movingPaneKeepsItsAlpha() {
        val glass = GlassPanes()
        glass.set(listOf(pane))
        repeat(20) { glass.frame() }
        val moved = pane.copy(left = 40f, right = 140f)
        glass.set(listOf(moved))
        val drawn = glass.frame().single()
        assertEquals(moved, drawn.pane)
        assertEquals(1f, drawn.alpha, 0f)
    }

    @Test
    fun longPauseBetweenFramesDoesNotSkipTheFade() {
        val glass = GlassPanes()
        glass.frame()
        glass.set(listOf(pane))
        val drawn = glass.frame(ms = 5_000).single()
        assertTrue(drawn.alpha < 0.5f)
    }

    @Test
    fun panesAreCapped() {
        val glass = GlassPanes()
        glass.set((1..20).map { pane.copy(id = it) })
        assertEquals(GlassPanes.MAX_PANES, glass.frame().size)
    }

    @Test
    fun resetForgetsFades() {
        val glass = GlassPanes()
        glass.set(listOf(pane))
        glass.frame()
        glass.reset()
        assertFalse(glass.animating)
        glass.set(emptyList())
        assertTrue(glass.frame().isEmpty())
    }
}
