package com.wallper.live

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wallper.live.TestCatalog.Companion.SCENE_A
import com.wallper.live.ui.components.TestTags
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Liquid Glass, checked on the real display: the glass under the controls shows the live
 * video (it moves with it, never goes black or freezes), panes coming and going fast do
 * not disturb playback, and the glass toolbar of the gallery keeps every control usable.
 */
@RunWith(AndroidJUnit4::class)
class GlassTest {
    private val app = AppRobot()

    @Before
    fun start() {
        app.launch()
    }

    @Test
    fun dockGlassShowsTheLiveVideo() {
        app.openFootage(SCENE_A)
        Screen.awaitMoving(app::videoArea, START_TIMEOUT_MS, "before glass")
        app.tap(TestTags.DOCK_SPEED)
        app.find(TestTags.DOCK_PANEL)
        SystemClock.sleep(GLASS_FADE_MS)

        // The panel's glass is the video seen through it: it changes as the video does.
        val area = glassArea(app.bounds(TestTags.DOCK_PANEL))
        var moving = 0
        var previous = Screen.shot()
        repeat(SAMPLES) {
            SystemClock.sleep(300)
            val current = Screen.shot()
            val diff = Screen.difference(previous, current, area)
            val stats = Screen.stats(current, area)
            Log.i("WallperTest", "glass sample $it: diff=%.2f $stats".format(diff))
            assertTrue("Glass went black ($stats)", stats.darkShare < 0.95)
            if (diff > GLASS_MOTION) moving++
            previous = current
        }
        assertTrue("Glass did not follow the video ($moving/$SAMPLES samples moved)", moving >= SAMPLES / 2)
        Screen.assertKeepsPlaying(app::videoArea, 1_500, "video beside the glass")
    }

    @Test
    fun panesComingAndGoingFastKeepPlaying() {
        app.openFootage(SCENE_A)
        Screen.awaitMoving(app::videoArea, START_TIMEOUT_MS, "before toggling")
        // Faster than the fades: panes are added and removed mid-animation.
        repeat(6) {
            app.tap(TestTags.DOCK_SPEED)
            SystemClock.sleep(120)
        }
        app.tap(TestTags.DOCK_FRAME)
        SystemClock.sleep(120)
        app.tap(TestTags.DOCK_FRAME)
        Screen.assertKeepsPlaying(app::videoArea, 2_500, "after toggling the glass panels")
        assertTrue("Dock lost", app.exists(TestTags.DOCK_SPEED))
    }

    @Test
    fun swipingUnderTheGlassKeepsPlaying() {
        app.openFootage(SCENE_A)
        Screen.awaitMoving(app::videoArea, START_TIMEOUT_MS, "before swiping")
        app.tap(TestTags.DOCK_SPEED)
        val old = app.title()
        app.swipeVideo(towardsLeft = true)
        app.awaitTitleChange(old)
        Screen.awaitMoving(app::videoArea, START_TIMEOUT_MS, "next page under the glass")
        app.swipeVideo(towardsLeft = false)
        Screen.awaitMoving(app::videoArea, START_TIMEOUT_MS, "previous page under the glass")
    }

    @Test
    fun galleryGlassToolbarKeepsControlsApart() {
        app.find(TestTags.GRID)
        val gallery = app.bounds(TestTags.TAB_GALLERY)
        val mine = app.bounds(TestTags.TAB_MINE)
        val import = app.bounds(TestTags.IMPORT)
        val minTarget = (48 * app.device.displaySizeDp.let { app.device.displayWidth.toFloat() / it.x }).toInt() - 1
        assertFalse("Import overlaps the tabs", Rect.intersects(import, mine) || Rect.intersects(import, gallery))
        assertTrue("Import is ${import.width()}x${import.height()}px", import.width() >= minTarget && import.height() >= minTarget)
        assertTrue("Tabs are ${mine.height()}px tall", mine.height() >= minTarget * 5 / 6)

        // Cards scroll under the glass; the tabs on top of them still take every tap.
        repeat(2) {
            val grid = app.bounds(TestTags.GRID)
            app.device.swipe(grid.centerX(), grid.top + grid.height() * 3 / 4, grid.centerX(), grid.top + grid.height() / 3, 20)
            SystemClock.sleep(300)
        }
        app.tap(TestTags.TAB_MINE)
        SystemClock.sleep(AppRobot.SETTLE_MS)
        assertTrue("Mine tab not selected", app.find(TestTags.TAB_MINE).isChecked || app.find(TestTags.TAB_MINE).isSelected)
        app.tap(TestTags.TAB_GALLERY)
        SystemClock.sleep(AppRobot.SETTLE_MS)
        assertTrue("Gallery tab not selected", app.find(TestTags.TAB_GALLERY).isChecked || app.find(TestTags.TAB_GALLERY).isSelected)
    }

    /** The inside of a glass pane, clear of its rim. */
    private fun glassArea(bounds: Rect): Rect {
        val inset = bounds.height() / 5
        return Rect(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
    }

    companion object {
        const val START_TIMEOUT_MS = 20_000L
        const val GLASS_FADE_MS = 600L
        const val SAMPLES = 6

        /** Blurred and tinted, the colour cycling still changes the glass by more than this. */
        const val GLASS_MOTION = 0.8
    }
}
