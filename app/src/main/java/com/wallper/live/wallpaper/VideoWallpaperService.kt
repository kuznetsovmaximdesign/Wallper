package com.wallper.live.wallpaper

import android.app.WallpaperColors
import android.app.wallpaper.WallpaperDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.Surface
import android.view.SurfaceHolder
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.wallper.live.WallperApplication
import com.wallper.live.core.Clip
import com.wallper.live.core.Foldables
import com.wallper.live.core.PanelKind
import com.wallper.live.core.WallpaperRole
import com.wallper.live.core.WallpaperRoles
import com.wallper.live.playback.LoopRenderer
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    private companion object {
        /** Shared by the cover and inner engines: where the hinge was last seen. */
        @Volatile var lastHingeAngle: Float? = null
        @Volatile var lastHingeNanos = 0L

        /** A reading this recent (the other panel was tracking while the hinge moved) is still true. */
        const val HINGE_FRESH_NANOS = 1_000_000_000L

        /** Time for one more (sharp) frame before drawing stops. */
        const val SETTLE_BEFORE_PAUSE_MS = 150L

        /** The boot-time poster is shown for a moment: a downscaled cover keeps it light. */
        const val POSTER_MAX_SIDE = 1440
    }

    private inner class VideoEngine : Engine() {

        private val container = (application as WallperApplication).container
        private val scope = MainScope()
        private var glView: EngineGlSurfaceView? = null
        private val renderer = LoopRenderer { glView?.requestRender() }

        private val role = MutableStateFlow(WallpaperRole.Home)

        @Volatile private var coverFile: File? = null
        @Volatile private var colors: WallpaperColors? = null

        /** The clip each screen plays, for [onApplyWallpaper]. */
        @Volatile private var clips: Map<WallpaperRole, Clip?> = emptyMap()

        private val foldable = Foldables.isFoldable(this@VideoWallpaperService)
        private val sensors = getSystemService(SensorManager::class.java)
        private var hingeRegistered = false

        private val hingeListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val angle = event.values[0]
                lastHingeAngle = angle
                lastHingeNanos = System.nanoTime()
                // A reading between the stops proves a fine sensor. (Exactly 0° or 180° proves
                // nothing: every sensor reports those when shut or flat.)
                if (angle % 90f != 0f) renderer.hingeCoarse = false
                renderer.setHingeAngle(angle)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        private val main = Handler(Looper.getMainLooper())

        /** Stops drawing once the sharp last frame is on screen (see [onVisibilityChanged]). */
        private val pauseDrawing = Runnable { glView?.onPause() }

        private val unlockReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (isVisible) renderer.reveal()
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)
            glView = EngineGlSurfaceView(this@VideoWallpaperService).apply {
                engineHolder = surfaceHolder
                setEGLContextClientVersion(3)
                preserveEGLContextOnPause = true
                setRenderer(renderer)
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
            container.playbackHub.register(this)
            // Unlocking keeps the same engine visible before Android 14: reveal on unlock too.
            ContextCompat.registerReceiver(
                this@VideoWallpaperService,
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )

            scope.launch {
                combine(container.settings.settings, role) { s, on -> s to on }.collect { (s, on) ->
                    val focus = s.clipIdFor(on)?.let(s::focusOf)
                    renderer.focusX = focus?.x ?: 0.5f
                    renderer.focusY = focus?.y ?: 0.5f
                    renderer.parallaxEnabled = s.parallax
                    renderer.revealEnabled = s.frostReveal
                    glView?.requestRender()
                }
            }
            scope.launch {
                combine(container.settings.settings, container.library.clips, role) { s, clips, on ->
                    clips.firstOrNull { it.id == s.clipIdFor(on) }?.let(container.library::coverOf)
                }.map { it?.path }.distinctUntilChanged().collect { path ->
                    coverFile = path?.let(::File)
                    // Decoded and quantised off the main thread; the system asks for it there.
                    colors = withContext(Dispatchers.IO) { computeColors(coverFile) }
                    notifyColorsChanged()
                    // Until the decoder has a frame (after boot, after the system reclaimed it)
                    // the screen shows the clip's cover instead of black.
                    renderer.setPoster(withContext(Dispatchers.IO) { decodePoster(coverFile) })
                    // The system settings may be showing this screen's picture: it changed.
                    runCatching {
                        contentResolver.notifyChange(WallpaperThumbnails.uri(this@VideoWallpaperService, role.value), null)
                    }
                }
            }
            scope.launch {
                combine(container.settings.settings, container.library.clips) { s, all ->
                    WallpaperRole.entries.associateWith { on -> all.firstOrNull { it.id == s.clipIdFor(on) } }
                }.collect { clips = it }
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            glView?.surfaceCreated(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            glView?.surfaceChanged(holder, format, width, height)
            refreshRole()
            renderer.panel = Foldables.classify(width, height, foldable)
            // The crease is vertical in the display's natural orientation (Fold, Pixel Fold).
            val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                displayContext?.display?.rotation ?: Surface.ROTATION_0
            } else {
                Surface.ROTATION_0
            }
            renderer.creaseVertical = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
            renderer.movingSide = Foldables.movingSide(rotation)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            glView?.surfaceDestroyed(holder)
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (visible) {
                // The inner panel follows the hinge as it opens. The cover panel lights up
                // when the phone is all but shut, after the hinge has stopped: it shows the
                // glass clearing, like a regular phone waking up.
                // Previews (wallpaper pickers) show the picture as it is, without the glass.
                if (renderer.panel != PanelKind.Inner && !isPreview) renderer.reveal()
                setHingeTracking(true)
                main.removeCallbacks(pauseDrawing)
                glView?.onResume()
                refreshRole()
                container.playbackHub.show(renderer.target, role.value)
            } else {
                container.playbackHub.hide(renderer.target)
                setHingeTracking(false)
                // The system may keep showing the last frame while the engine is hidden
                // (Samsung's lock screen editor shows it frozen): make it a sharp one, then stop.
                renderer.settle()
                main.removeCallbacks(pauseDrawing)
                main.postDelayed(pauseDrawing, SETTLE_BEFORE_PAUSE_MS)
            }
        }

        override fun onWallpaperFlagsChanged(which: Int) {
            super.onWallpaperFlagsChanged(which)
            refreshRole()
        }

        /** Follows the hinge only while visible on a foldable (the sensor costs power). */
        private fun setHingeTracking(enabled: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            if (!foldable || enabled == hingeRegistered) return
            val sensor = sensors?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) ?: return
            hingeRegistered = if (enabled) {
                renderer.hingeCoarse = sensor.resolution >= 30f
                // A panel that lights up mid-unfold starts where the hinge is: from the cover
                // panel's reading if it was just tracking, else from the sensor's first
                // reading (delivered on registration). A stale angle would sweep the glass
                // in from the wrong place. A silent sensor simply leaves the picture sharp.
                if (renderer.panel == PanelKind.Inner) {
                    val last = lastHingeAngle
                    if (last != null && System.nanoTime() - lastHingeNanos < HINGE_FRESH_NANOS) {
                        renderer.snapHinge(last)
                    } else {
                        renderer.awaitHinge()
                    }
                }
                sensors.registerListener(hingeListener, sensor, SensorManager.SENSOR_DELAY_GAME)
            } else {
                sensors.unregisterListener(hingeListener)
                false
            }
        }

        /** Home or lock screen? Only Android 14+ can tell (and only it can differ). */
        private fun refreshRole() {
            val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WallpaperRoles.fromFlags(wallpaperFlags)
            } else {
                WallpaperRole.Home
            }
            if (next == role.value) return
            role.value = next
            if (isVisible) container.playbackHub.updateRole(renderer.target, next)
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int,
        ) {
            renderer.setParallax(xOffset - 0.5f)
        }

        /**
         * Android 16+: what the system wallpaper settings show for this wallpaper. Without it
         * they show the static thumbnail (the app icon); with it, the cover of the clip itself.
         */
        @RequiresApi(Build.VERSION_CODES.BAKLAVA)
        override fun onApplyWallpaper(which: Int): WallpaperDescription {
            val on = WallpaperRoles.fromFlags(which)
            val clip = clips[on]
            return WallpaperDescription.Builder()
                .setThumbnail(WallpaperThumbnails.uri(this@VideoWallpaperService, on))
                .apply {
                    if (clip != null) {
                        setId(clip.id)
                        setTitle(clip.title)
                    }
                }
                .build()
        }

        /** Lets Material You theme the system UI from the actual video frame. */
        override fun onComputeColors(): WallpaperColors? = colors

        private fun computeColors(cover: File?): WallpaperColors? {
            val file = cover?.takeIf { it.exists() } ?: return null
            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
            val bitmap = runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull() ?: return null
            return try {
                runCatching { WallpaperColors.fromBitmap(bitmap) }.getOrNull()
            } finally {
                bitmap.recycle()
            }
        }

        private fun decodePoster(cover: File?): Bitmap? {
            val file = cover?.takeIf { it.exists() } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.path, bounds) }
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            var sample = 1
            while (longest / (sample * 2) >= POSTER_MAX_SIDE) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()
        }

        override fun onDestroy() {
            main.removeCallbacks(pauseDrawing)
            runCatching { unregisterReceiver(unlockReceiver) }
            setHingeTracking(false)
            scope.cancel()
            container.playbackHub.forget(renderer.target)
            container.playbackHub.unregister(this)
            renderer.release()
            glView?.release()
            glView = null
            super.onDestroy()
        }
    }
}
