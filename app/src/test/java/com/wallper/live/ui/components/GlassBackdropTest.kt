package com.wallper.live.ui.components

import androidx.compose.ui.geometry.Rect
import com.wallper.live.playback.GlassPanes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Window bounds of glass controls become GL pixels of each video underneath. */
class GlassBackdropTest {

    private val screen = Rect(0f, 0f, 1080f, 2400f)

    @Test
    fun paneMapsToBottomLeftOrigin() {
        val dock = Rect(100f, 2200f, 980f, 2328f)
        val local = GlassBackdrop.localPanes(mapOf(7 to GlassBackdrop.Pane(dock, 64f)), screen).single()
        assertEquals(GlassPanes.Pane(7, left = 100f, bottom = 72f, right = 980f, top = 200f, radius = 64f), local)
    }

    @Test
    fun pageScrolledAsideSeesTheDockShifted() {
        // Pager halfway: this page starts at x = -540.
        val page = Rect(-540f, 0f, 540f, 2400f)
        val dock = Rect(100f, 2200f, 980f, 2328f)
        val local = GlassBackdrop.localPanes(mapOf(1 to GlassBackdrop.Pane(dock, 64f)), page).single()
        assertEquals(640f, local.left, 0f)
        assertEquals(1520f, local.right, 0f)
        assertEquals(72f, local.bottom, 0f)
    }

    @Test
    fun paneOffTheVideoIsSkipped() {
        val page = Rect(1080f, 0f, 2160f, 2400f) // the next page, still off screen
        val chip = Rect(40f, 60f, 200f, 120f)
        assertTrue(GlassBackdrop.localPanes(mapOf(1 to GlassBackdrop.Pane(chip, 30f)), page).isEmpty())
    }

    @Test
    fun videoBelowTheStatusBarUsesItsOwnTop() {
        val video = Rect(0f, 100f, 1080f, 2100f)
        val chip = Rect(40f, 150f, 200f, 210f)
        val local = GlassBackdrop.localPanes(mapOf(1 to GlassBackdrop.Pane(chip, 30f)), video).single()
        assertEquals(1950f, local.top, 0f)
        assertEquals(1890f, local.bottom, 0f)
    }
}
