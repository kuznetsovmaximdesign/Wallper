package com.wallper.live.wallpaper

import android.app.WallpaperManager
import com.wallper.live.core.WallpaperRole
import com.wallper.live.core.WallpaperRoles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WallpaperThumbnailsTest {

    @Test
    fun eachScreenHasItsOwnAddress() {
        for (role in WallpaperRole.entries) {
            assertEquals(role, WallpaperThumbnails.roleOf(listOf(WallpaperThumbnails.segmentOf(role))))
        }
        assertEquals(WallpaperRole.entries.size, WallpaperRole.entries.map(WallpaperThumbnails::segmentOf).toSet().size)
    }

    @Test
    fun anythingElseIsNotAThumbnail() {
        assertNull(WallpaperThumbnails.roleOf(emptyList()))
        assertNull(WallpaperThumbnails.roleOf(listOf("library.json")))
        assertNull(WallpaperThumbnails.roleOf(listOf("..", "home")))
        assertNull(WallpaperThumbnails.roleOf(listOf("home", "extra")))
        assertNull(WallpaperThumbnails.roleOf(listOf("Home")))
    }

    @Test
    fun applyingPicksTheScreenItIsAppliedTo() {
        assertEquals(WallpaperRole.Lock, WallpaperRoles.fromFlags(WallpaperManager.FLAG_LOCK))
        assertEquals(WallpaperRole.Home, WallpaperRoles.fromFlags(WallpaperManager.FLAG_SYSTEM))
        // Both screens at once: the home screen's clip (the lock one is the same then).
        assertEquals(
            WallpaperRole.Home,
            WallpaperRoles.fromFlags(WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK),
        )
    }
}
