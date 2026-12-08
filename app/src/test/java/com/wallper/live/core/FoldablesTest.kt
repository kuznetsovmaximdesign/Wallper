package com.wallper.live.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Real panel sizes in pixels, in both orientations. */
class FoldablesTest {

    private fun kind(width: Int, height: Int) = Foldables.classify(width, height, foldable = true)

    @Test
    fun galaxyFoldPanels() {
        // Z Fold7: inner 1968×2184, cover 1080×2520.
        assertEquals(PanelKind.Inner, kind(1968, 2184))
        assertEquals(PanelKind.Inner, kind(2184, 1968))
        assertEquals(PanelKind.Cover, kind(1080, 2520))
        assertEquals(PanelKind.Cover, kind(2520, 1080))
        // Z Fold5: inner 1812×2176, cover 904×2316.
        assertEquals(PanelKind.Inner, kind(1812, 2176))
        assertEquals(PanelKind.Cover, kind(904, 2316))
    }

    @Test
    fun honorMagicVPanels() {
        // Magic V3: inner 2156×2344, cover 1060×2376. Magic V5: inner 2172×2352, cover 1116×2376.
        assertEquals(PanelKind.Inner, kind(2156, 2344))
        assertEquals(PanelKind.Cover, kind(1060, 2376))
        assertEquals(PanelKind.Inner, kind(2352, 2172))
        assertEquals(PanelKind.Cover, kind(1116, 2376))
    }

    @Test
    fun pixelFoldPanels() {
        // Pixel 9 Pro Fold: inner 2076×2152, cover 1080×2424.
        assertEquals(PanelKind.Inner, kind(2076, 2152))
        assertEquals(PanelKind.Cover, kind(1080, 2424))
    }

    @Test
    fun regularPhonesAndUnknownSizes() {
        assertEquals(PanelKind.Regular, Foldables.classify(1080, 2400, foldable = false))
        assertEquals(PanelKind.Regular, Foldables.classify(2200, 2400, foldable = false))
        assertEquals(PanelKind.Regular, kind(0, 2400))
    }

    @Test
    fun theCoverLeafSwingsFromTheNaturalLeftEdge() {
        // Fold and Honor Magic V open like a book: the cover-screen leaf swings out left.
        assertEquals(-1f, Foldables.movingSide(0), 0f)
        assertEquals(-1f, Foldables.movingSide(1), 0f) // left edge now at the bottom
        assertEquals(1f, Foldables.movingSide(2), 0f)
        assertEquals(1f, Foldables.movingSide(3), 0f)
    }
}
