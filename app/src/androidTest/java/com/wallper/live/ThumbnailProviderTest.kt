package com.wallper.live

import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wallper.live.core.Clip
import com.wallper.live.core.ClipOrigin
import com.wallper.live.core.WallpaperRole
import com.wallper.live.core.WallpaperTarget
import com.wallper.live.wallpaper.WallpaperThumbnails
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The picture the system wallpaper settings show (Android 16+): the cover of the clip that
 * plays on that screen, following the user's choice, and nothing else.
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val container = (context.applicationContext as WallperApplication).container
    private val resolver = context.contentResolver
    private val added = ArrayList<String>()
    private val before = runBlocking { container.settings.settings.first() }

    @After
    fun cleanUp(): Unit = runBlocking {
        for (id in added) {
            container.library.remove(id)
            container.settings.forget(id)
        }
        before.activeClipId?.let { container.settings.assign(it, WallpaperTarget.Home) }
        before.lockClipId?.let { container.settings.assign(it, WallpaperTarget.Lock) }
    }

    @Test
    fun eachScreenShowsTheCoverOfItsOwnClip(): Unit = runBlocking {
        val home = clip("thumb-home", byteArrayOf(1, 2, 3))
        val lock = clip("thumb-lock", byteArrayOf(4, 5, 6, 7))
        container.settings.assign(home.id, WallpaperTarget.Both)
        assertArrayEquals(byteArrayOf(1, 2, 3), read(WallpaperRole.Home))
        assertArrayEquals("one clip on both screens", byteArrayOf(1, 2, 3), read(WallpaperRole.Lock))

        container.settings.assign(lock.id, WallpaperTarget.Lock)
        assertArrayEquals(byteArrayOf(1, 2, 3), read(WallpaperRole.Home))
        assertArrayEquals("the same address follows the new clip", byteArrayOf(4, 5, 6, 7), read(WallpaperRole.Lock))

        resolver.query(WallpaperThumbnails.uri(context, WallpaperRole.Lock), null, null, null, null)!!.use {
            it.moveToFirst()
            assertEquals(4L, it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        assertEquals("image/jpeg", resolver.getType(WallpaperThumbnails.uri(context, WallpaperRole.Home)))
    }

    @Test
    fun thumbnailsAreReadOnlyAndNothingElseIsServed(): Unit = runBlocking {
        val home = clip("thumb-only", byteArrayOf(9))
        container.settings.assign(home.id, WallpaperTarget.Both)
        val uri = WallpaperThumbnails.uri(context, WallpaperRole.Home)
        try {
            resolver.openOutputStream(uri)?.close()
            fail("A thumbnail must not be writable")
        } catch (expected: SecurityException) {
        } catch (expected: FileNotFoundException) {
        }
        val other = uri.buildUpon().path("library.json").build()
        try {
            resolver.openInputStream(other)?.close()
            fail("Only the two thumbnails are served")
        } catch (expected: FileNotFoundException) {
        }
    }

    private suspend fun clip(id: String, cover: ByteArray): Clip {
        val video = container.library.newFile("$id.mp4").apply { writeBytes(byteArrayOf(0)) }
        val picture = container.library.newFile("$id.jpg").apply { writeBytes(cover) }
        val clip = Clip(
            id = id,
            title = id,
            origin = ClipOrigin.Device,
            fileName = video.name,
            coverFileName = picture.name,
            loopMs = 10_000,
            fadeMs = 1_000,
            width = 1080,
            height = 1920,
            createdAt = 0,
        )
        container.library.add(clip)
        added += id
        return clip
    }

    private fun read(role: WallpaperRole): ByteArray =
        resolver.openInputStream(WallpaperThumbnails.uri(context, role))!!.use { it.readBytes() }
}
