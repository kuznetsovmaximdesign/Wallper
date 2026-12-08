package com.wallper.live.playback

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.wallper.live.core.PanelKind
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Composites up to two video decoder outputs (external OES textures):
 *  - cover-crops the video to any surface aspect (phone, foldable inner screen, tablet),
 *  - positions the crop by a user-chosen focus point plus launcher parallax,
 *  - cross-fades the back layer over the front one to hide the loop seam,
 *  - dithers the output so 10-bit skies do not band on 8-bit panels,
 *  - optionally "defrosts" the picture when the wallpaper appears (wake, unlock,
 *    unfold): it starts as frosted glass and resolves to the sharp video,
 *  - on foldables, follows the hinge like iPhone Duo: each half of the inner panel is
 *    a pane of frosted glass hinged at the crease (blurrier and darker towards its far
 *    edge, slightly bent in perspective) that clears as the phone opens flat; the cover
 *    panel frosts over during the first degrees of opening. Only while the hinge moves:
 *    at rest the picture is sharp at any angle (see [HingeFrost]).
 *
 * GL work happens on the GLSurfaceView thread; [target] is touched on the main thread.
 */
class LoopRenderer(private val requestRender: () -> Unit) : GLSurfaceView.Renderer {

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var front = 0
    @Volatile private var mix = 0f
    @Volatile private var videoAspect = 16f / 9f
    @Volatile var focusX = 0.5f
    @Volatile var focusY = 0.5f
    @Volatile var parallaxEnabled = true
    @Volatile private var parallaxTarget = 0f
    private var parallax = 0f

    @Volatile var revealEnabled = false
        set(value) {
            field = value
            hingeFrost.enabled = value
        }

    /** Hinge-driven glass of foldable panels. */
    private val hingeFrost = HingeFrost()

    /** A still shown until the first video frame (the clip's cover): never black at boot. */
    @Volatile private var pendingPoster: Bitmap? = null
    @Volatile private var posterChanged = false
    private val posterTex = IntArray(1)
    private var posterAspect = 0f
    private var posterProgram = 0
    private var uPosterTex = 0
    private var uPosterScale = 0
    private var uPosterOffset = 0

    /** Liquid Glass panes under the controls laid over this video (set by the UI). */
    val glass = GlassPanes()

    /** Display density, for the glass rim (a couple of dp wide). */
    @Volatile var density = 2.75f

    /**
     * Main-thread callback: true once a video picture is on the surface, false while it
     * shows black (no frame yet). Lets the UI keep a still above it instead of black.
     */
    @Volatile var onPictureChanged: ((Boolean) -> Unit)? = null
    private var showingPicture = false

    /** Panel this renderer draws on; only foldable panels react to the hinge. */
    var panel: PanelKind
        get() = hingeFrost.panel
        set(value) {
            hingeFrost.panel = value
        }

    /** True when the crease runs vertically on screen (the natural orientation). */
    @Volatile var creaseVertical = true

    /**
     * Side of the crease whose leaf swings when the phone opens, along the axis across the
     * crease in GL space: -1 left (or bottom), 1 right (or top). See [Foldables.movingSide].
     */
    @Volatile var movingSide = -1f

    /**
     * Coarse sensors (Samsung reports only 0/90/180°) need a softer spring so the
     * jumps between stops turn into one smooth motion.
     */
    var hingeCoarse: Boolean
        get() = hingeFrost.coarse
        set(value) {
            hingeFrost.coarse = value
        }

    @Volatile private var revealRequested = false
    @Volatile private var settleRequested = false
    private var revealStartNanos = 0L
    private var frost = 0f

    private var program = 0
    private var frostProgram = 0
    private var uFrostTex = 0
    private var uFrostAmount = 0
    private var uFrostTexel = 0
    private var uFrostFold = 0
    private var uFrostCrease = 0
    private var glassProgram = 0
    private var uGlassTex = 0
    private var uGlassSize = 0
    private var uGlassRect = 0
    private var uGlassRadius = 0
    private var uGlassBevel = 0
    private var uGlassAlpha = 0
    private var uGlassDensity = 0
    private val frostFbo = IntArray(1)
    private val frostTex = IntArray(1)
    private var frostWidth = 0
    private var frostHeight = 0
    private var uTex = IntArray(2)
    private var uSt = IntArray(2)
    private var uScale = 0
    private var uOffset = 0
    private var uMix = 0
    private var width = 1
    private var height = 1

    private val textures = IntArray(2)
    private val surfaceTextures = arrayOfNulls<SurfaceTexture>(2)
    private val frameAvailable = Array(2) { AtomicBoolean(false) }
    @Volatile private var lastFrameNanos = 0L
    private val hasFrame = BooleanArray(2)
    private val matrices = Array(2) { FloatArray(16) }

    private var surfaces: List<Surface>? = null

    /** The [VideoTarget] facade used by sessions (main thread). */
    val target: VideoTarget = object : VideoTarget {
        override val surfaces: List<Surface>? get() = this@LoopRenderer.surfaces
        override var onSurfacesChanged: (() -> Unit)? = null
        override val lastFrameNanos: Long get() = this@LoopRenderer.lastFrameNanos

        override fun present(front: Int, mix: Float) {
            this@LoopRenderer.front = front
            this@LoopRenderer.mix = mix
            requestRender()
        }

        override fun setVideoSize(width: Int, height: Int, pixelRatio: Float) {
            if (width > 0 && height > 0) {
                videoAspect = width * pixelRatio / height
                requestRender()
            }
        }
    }

    /**
     * Plays the frosted-glass reveal: the next frames start fully frosted and resolve
     * to the sharp picture. Ignored when [revealEnabled] is off.
     */
    fun reveal() {
        if (!revealEnabled) return
        revealRequested = true
        requestRender()
    }

    /** Jumps straight to [degrees] (e.g. when a panel lights up mid-unfold). */
    fun snapHinge(degrees: Float) {
        hingeFrost.snap(degrees, System.nanoTime())
        requestRender()
    }

    /**
     * The next frame is drawn sharp, with no glass. Used before the surface stops being
     * drawn: the system can keep showing its last frame (Samsung's lock screen editor,
     * the recents and wallpaper pickers), and a frosted one would stay frosted there.
     */
    fun settle() {
        revealRequested = false
        settleRequested = true
        hingeFrost.rest()
        requestRender()
    }

    /** The hinge angle is not known yet: start the glass from the next reading. */
    fun awaitHinge() {
        hingeFrost.awaitReading()
        requestRender()
    }

    /** A hinge sensor reading (180 = flat/open, 0 = closed). */
    fun setHingeAngle(degrees: Float) {
        hingeFrost.onHinge(degrees, System.nanoTime())
        requestRender()
    }

    /**
     * Shows [bitmap] (cover-cropped, at the focus point) while no video frame is on the
     * surface, e.g. right after boot while the decoder starts. Null removes it.
     */
    fun setPoster(bitmap: Bitmap?) {
        pendingPoster = bitmap
        posterChanged = true
        requestRender()
    }

    /** Launcher page offset, -0.5 (first page) .. 0.5 (last page). */
    fun setParallax(offset: Float) {
        parallaxTarget = offset.coerceIn(-0.5f, 0.5f)
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        releaseTextures()
        program = buildProgram(FRAGMENT)
        uTex[0] = GLES30.glGetUniformLocation(program, "uTex0")
        uTex[1] = GLES30.glGetUniformLocation(program, "uTex1")
        uSt[0] = GLES30.glGetUniformLocation(program, "uSt0")
        uSt[1] = GLES30.glGetUniformLocation(program, "uSt1")
        uScale = GLES30.glGetUniformLocation(program, "uScale")
        uOffset = GLES30.glGetUniformLocation(program, "uOffset")
        uMix = GLES30.glGetUniformLocation(program, "uMix")

        frostProgram = buildProgram(FROST_FRAGMENT)
        uFrostTex = GLES30.glGetUniformLocation(frostProgram, "uFrostTex")
        uFrostAmount = GLES30.glGetUniformLocation(frostProgram, "uAmount")
        uFrostTexel = GLES30.glGetUniformLocation(frostProgram, "uTexel")
        uFrostFold = GLES30.glGetUniformLocation(frostProgram, "uFold")
        uFrostCrease = GLES30.glGetUniformLocation(frostProgram, "uCrease")
        posterProgram = buildProgram(POSTER_FRAGMENT)
        uPosterTex = GLES30.glGetUniformLocation(posterProgram, "uPoster")
        uPosterScale = GLES30.glGetUniformLocation(posterProgram, "uScale")
        uPosterOffset = GLES30.glGetUniformLocation(posterProgram, "uOffset")
        posterTex[0] = 0 // the old context and its textures are gone
        posterChanged = pendingPoster != null
        glassProgram = buildProgram(GLASS_FRAGMENT)
        uGlassTex = GLES30.glGetUniformLocation(glassProgram, "uTex")
        uGlassSize = GLES30.glGetUniformLocation(glassProgram, "uSize")
        uGlassRect = GLES30.glGetUniformLocation(glassProgram, "uRect")
        uGlassRadius = GLES30.glGetUniformLocation(glassProgram, "uRadius")
        uGlassBevel = GLES30.glGetUniformLocation(glassProgram, "uBevel")
        uGlassAlpha = GLES30.glGetUniformLocation(glassProgram, "uAlpha")
        uGlassDensity = GLES30.glGetUniformLocation(glassProgram, "uDensity")
        glass.reset()
        frostWidth = 0
        frostHeight = 0

        GLES30.glGenTextures(2, textures, 0)
        val created = ArrayList<Surface>(2)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[i])
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val st = SurfaceTexture(textures[i])
            // Delivered on a thread of their own: 30–60 messages a second per video would
            // otherwise land on the main thread (the GL thread has no looper).
            st.setOnFrameAvailableListener({
                lastFrameNanos = System.nanoTime()
                frameAvailable[i].set(true)
                requestRender()
            }, FrameSignals.handler)
            surfaceTextures[i] = st
            hasFrame[i] = false
            created += Surface(st)
        }
        main.post {
            val previous = surfaces
            surfaces = created
            target.onSurfacesChanged?.invoke()
            previous?.forEach { it.release() }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = maxOf(width, 1)
        this.height = maxOf(height, 1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        for (i in 0..1) {
            val st = surfaceTextures[i] ?: continue
            if (frameAvailable[i].getAndSet(false)) {
                try {
                    st.updateTexImage()
                    st.getTransformMatrix(matrices[i])
                    hasFrame[i] = true
                } catch (e: RuntimeException) {
                    Log.w(TAG, "updateTexImage failed", e)
                }
            }
        }

        val enabledTarget = if (parallaxEnabled) parallaxTarget else 0f
        parallax += (enabledTarget - parallax) * 0.18f
        if (abs(enabledTarget - parallax) > 0.0005f) requestRender() else parallax = enabledTarget

        val f = front
        val b = 1 - f
        if (program == 0 || !hasFrame[f]) {
            uploadPoster()
            if (!drawPoster()) {
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            }
            reportPicture(false)
            return
        }
        if (posterChanged) uploadPoster()
        reportPicture(true)

        // Cover crop in normalised video coordinates.
        val surfaceAspect = width.toFloat() / height
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > surfaceAspect) {
            scaleX = surfaceAspect / videoAspect
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = videoAspect / surfaceAspect
        }
        // Parallax pans across the spare width (most of it on portrait phones).
        val fx = (focusX + parallax * PARALLAX_RANGE).coerceIn(0f, 1f)
        val fy = 1f - focusY // GL texture space grows upwards
        updateFrost(hasFrame[f])
        val fold = updateFold()
        val panes = glass.update(System.nanoTime())
        if (glass.animating) requestRender()
        val frosted = (frost > 0f || fold > FOLD_EPSILON) && frostProgram != 0
        val glassy = panes.isNotEmpty() && glassProgram != 0
        if ((frosted || glassy) && ensureFrostTarget()) {
            // Pass 1: the composite at half size into a mip-mapped texture (a quarter of the
            // pixels to blur, so unfolding stays at full frame rate while the system is busy).
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frostFbo[0])
            GLES30.glViewport(0, 0, frostWidth, frostHeight)
            drawVideo(f, b, scaleX, scaleY, fx, fy)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frostTex[0])
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            // Pass 2: the sharp picture, with the glass blended over it.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
            drawVideo(f, b, scaleX, scaleY, fx, fy)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frostTex[0])
            if (frosted) drawFrost(fold)
            if (glassy) drawGlass(panes)
            GLES30.glDisable(GLES30.GL_BLEND)
            if (frost > 0f) requestRender()
        } else {
            drawVideo(f, b, scaleX, scaleY, fx, fy)
        }
    }

    /** Frost over the whole picture: lightly frosted glass fades in and out, no jump to sharp. */
    private fun drawFrost(fold: Float) {
        GLES30.glUseProgram(frostProgram)
        GLES30.glUniform1i(uFrostTex, 0)
        GLES30.glUniform1f(uFrostAmount, frost)
        GLES30.glUniform2f(uFrostTexel, 1f / frostWidth, 1f / frostHeight)
        GLES30.glUniform1f(uFrostFold, fold)
        // x: 0 = uniform frost (cover), 1 = hinged leaf (inner); y: crease vertical?
        // z: which side of the crease swings (-1: left/bottom, 1: right/top in GL space).
        GLES30.glUniform3f(
            uFrostCrease,
            if (panel == PanelKind.Inner) 1f else 0f,
            if (creaseVertical) 1f else 0f,
            movingSide,
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /**
     * Liquid Glass under the controls: each pane is the live video seen through a thick
     * rounded lens (blurred, bent inwards near its rim, slightly dispersed, lit along the
     * top edge). Scissored to the pane, so it costs only the pixels it covers.
     */
    private fun drawGlass(panes: Collection<GlassPanes.Drawn>) {
        GLES30.glUseProgram(glassProgram)
        GLES30.glUniform1i(uGlassTex, 0)
        GLES30.glUniform2f(uGlassSize, width.toFloat(), height.toFloat())
        GLES30.glUniform1f(uGlassDensity, density)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        for (drawn in panes) {
            val p = drawn.pane
            if (drawn.alpha <= 0f || p.right <= 0f || p.top <= 0f || p.left >= width || p.bottom >= height) continue
            val left = floor(p.left).toInt() - 1
            val bottom = floor(p.bottom).toInt() - 1
            GLES30.glScissor(left, bottom, ceil(p.right).toInt() + 1 - left, ceil(p.top).toInt() + 1 - bottom)
            GLES30.glUniform4f(uGlassRect, p.left, p.bottom, p.right, p.top)
            GLES30.glUniform1f(uGlassRadius, p.radius)
            GLES30.glUniform1f(uGlassBevel, minOf(p.radius, GLASS_BEVEL_DP * density).coerceAtLeast(1f))
            GLES30.glUniform1f(uGlassAlpha, drawn.alpha)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    /** Uploads a new poster (GL thread); the bitmap is not needed after that. */
    private fun uploadPoster() {
        if (!posterChanged) return
        posterChanged = false
        // Kept (small, downscaled): a new GL context after a surface change needs it again.
        val bitmap = pendingPoster
        if (posterTex[0] != 0) {
            GLES30.glDeleteTextures(1, posterTex, 0)
            posterTex[0] = 0
        }
        if (bitmap == null || bitmap.isRecycled || bitmap.width == 0 || bitmap.height == 0) return
        GLES30.glGenTextures(1, posterTex, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, posterTex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        try {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            posterAspect = bitmap.width.toFloat() / bitmap.height
        } catch (e: RuntimeException) {
            Log.w(TAG, "poster upload failed", e)
            GLES30.glDeleteTextures(1, posterTex, 0)
            posterTex[0] = 0
        }
    }

    /** Draws the poster where the video will be; false when there is none. */
    private fun drawPoster(): Boolean {
        if (posterTex[0] == 0 || posterProgram == 0 || posterAspect <= 0f) return false
        val surfaceAspect = width.toFloat() / height
        val scaleX = if (posterAspect > surfaceAspect) surfaceAspect / posterAspect else 1f
        val scaleY = if (posterAspect > surfaceAspect) 1f else posterAspect / surfaceAspect
        val fx = (focusX + parallax * PARALLAX_RANGE).coerceIn(0f, 1f)
        val fy = focusY // bitmap rows run downwards, like the focus point
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(posterProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, posterTex[0])
        GLES30.glUniform1i(uPosterTex, 0)
        GLES30.glUniform2f(uPosterScale, scaleX, scaleY)
        GLES30.glUniform2f(uPosterOffset, (1f - scaleX) * fx, (1f - scaleY) * fy)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    private fun reportPicture(showing: Boolean) {
        if (showing == showingPicture) return
        showingPicture = showing
        main.post { onPictureChanged?.invoke(showing) }
    }

    private fun drawVideo(f: Int, b: Int, scaleX: Float, scaleY: Float, fx: Float, fy: Float) {
        GLES30.glUseProgram(program)
        GLES30.glUniform2f(uScale, scaleX, scaleY)
        GLES30.glUniform2f(uOffset, (1f - scaleX) * fx, (1f - scaleY) * fy)
        GLES30.glUniform1f(uMix, if (hasFrame[b]) mix else 0f)

        bindLayer(0, f)
        bindLayer(1, b)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** Fold amount 0..1 of the hinge-driven glass; keeps frames coming while it changes. */
    private fun updateFold(): Float {
        val fold = hingeFrost.update(System.nanoTime())
        if (hingeFrost.animating) requestRender()
        return fold
    }

    /** Advances the reveal animation; it starts once a video frame is on screen. */
    private fun updateFrost(hasPicture: Boolean) {
        if (settleRequested) {
            settleRequested = false
            frost = 0f
        }
        if (revealRequested) {
            revealRequested = false
            frost = 1f
            revealStartNanos = 0L
        }
        if (frost <= 0f) return
        if (!hasPicture) return
        val now = System.nanoTime()
        if (revealStartNanos == 0L) revealStartNanos = now + REVEAL_HOLD_NANOS
        val t = ((now - revealStartNanos).toFloat() / REVEAL_NANOS).coerceIn(0f, 1f)
        val eased = 1f - (1f - t) * (1f - t) * (1f - t) // ease-out cubic
        frost = if (t >= 1f) 0f else 1f - eased
    }

    private fun ensureFrostTarget(): Boolean {
        val w = (width / 2).coerceAtLeast(1)
        val h = (height / 2).coerceAtLeast(1)
        if (frostWidth == w && frostHeight == h && frostFbo[0] != 0) return true
        if (frostFbo[0] != 0) {
            GLES30.glDeleteFramebuffers(1, frostFbo, 0)
            GLES30.glDeleteTextures(1, frostTex, 0)
        }
        GLES30.glGenTextures(1, frostTex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frostTex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, frostFbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frostFbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, frostTex[0], 0,
        )
        val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!complete) {
            Log.w(TAG, "frost framebuffer incomplete")
            return false
        }
        frostWidth = w
        frostHeight = h
        return true
    }

    private fun bindLayer(unit: Int, index: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[index])
        GLES30.glUniform1i(uTex[unit], unit)
        GLES30.glUniformMatrix4fv(uSt[unit], 1, false, matrices[index], 0)
    }

    /** Releases decoder surfaces; call after the session has been detached. */
    fun release() {
        main.post {
            surfaces?.forEach { it.release() }
            surfaces = null
        }
        releaseTextures()
    }

    private fun releaseTextures() {
        for (i in 0..1) {
            surfaceTextures[i]?.setOnFrameAvailableListener(null)
            surfaceTextures[i]?.release()
            surfaceTextures[i] = null
            hasFrame[i] = false
            frameAvailable[i].set(false)
        }
    }

    private fun buildProgram(fragment: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val status = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            Log.e(TAG, "link: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) Log.e(TAG, "compile: " + GLES30.glGetShaderInfoLog(shader))
        return shader
    }

    private companion object {
        const val TAG = "LoopRenderer"
        const val PARALLAX_RANGE = 0.6f
        const val REVEAL_NANOS = 950_000_000f
        const val REVEAL_HOLD_NANOS = 120_000_000L
        const val FOLD_EPSILON = 0.002f
        const val GLASS_BEVEL_DP = 16f

        // Full-screen triangle generated from gl_VertexID: no vertex buffers needed.
        const val VERTEX = """#version 300 es
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

        const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex0;
uniform samplerExternalOES uTex1;
uniform mat4 uSt0;
uniform mat4 uSt1;
uniform vec2 uScale;
uniform vec2 uOffset;
uniform float uMix;
in vec2 vUv;
out vec4 fragColor;

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec4 uv = vec4(vUv * uScale + uOffset, 0.0, 1.0);
    vec3 color = texture(uTex0, (uSt0 * uv).xy).rgb;
    if (uMix > 0.0) {
        vec3 next = texture(uTex1, (uSt1 * uv).xy).rgb;
        color = mix(color, next, smoothstep(0.0, 1.0, uMix));
    }
    // Triangular dither: removes banding when 10-bit video meets an 8-bit surface.
    float d = hash(gl_FragCoord.xy) + hash(gl_FragCoord.yx + 19.19) - 1.0;
    fragColor = vec4(color + d / 255.0, 1.0);
}
"""

        // Frosted glass: a blurred mip level, a milky veil and a slight zoom that
        // settles as the glass clears. With uCrease.x = 1 each half of the inner panel
        // is a hinged pane: frost and shade grow towards its far edge, which is also
        // bent slightly in perspective (iPhone Duo style).
        const val FROST_FRAGMENT = """#version 300 es
precision highp float;
uniform sampler2D uFrostTex;
uniform float uAmount;
uniform float uFold;
uniform vec3 uCrease;
uniform vec2 uTexel;
in vec2 vUv;
out vec4 fragColor;

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

const vec2 POISSON[12] = vec2[12](
    vec2(-0.326, -0.406), vec2(-0.840, -0.074), vec2(-0.696, 0.457), vec2(-0.203, 0.621),
    vec2(0.962, -0.195), vec2(0.473, -0.480), vec2(0.519, 0.767), vec2(0.185, -0.893),
    vec2(0.507, 0.064), vec2(0.896, 0.412), vec2(-0.322, -0.933), vec2(-0.792, -0.598)
);

void main() {
    vec2 uv = (vUv - 0.5) / (1.0 + 0.07 * uAmount) + 0.5;

    // iPhone Duo: only the leaf that swings (the one carrying the cover screen) is glass.
    // Sharp at the hinge, blurrier and darker towards its far edge; the other half stays
    // sharp. uCrease.z says which side of the crease swings.
    bool hinged = uCrease.x > 0.5;
    float across = uCrease.y > 0.5 ? vUv.x : vUv.y;   // coordinate across the crease
    float edge = hinged ? clamp((across - 0.5) * 2.0 * uCrease.z, 0.0, 1.0) : 1.0;
    float fold = uFold * (hinged ? pow(edge, 1.35) : 1.0);
    if (hinged && edge > 0.0) {
        // Perspective: the far edge of the tilted leaf looks shorter.
        float squeeze = 1.0 - 0.09 * uFold * edge;
        if (uCrease.y > 0.5) uv.y = (uv.y - 0.5) * (1.0 / squeeze) + 0.5;
        else uv.x = (uv.x - 0.5) * (1.0 / squeeze) + 0.5;
    }

    float amount = max(uAmount, fold);
    // Fractional mip level + a 12-tap Poisson disk rotated per pixel: a smooth, round
    // blur without the blockiness of plain mip sampling, continuous as amount changes.
    // The texture is half size, already one mip level down.
    float lod = max(amount * 5.5 - 1.0, 0.0);
    float radius = exp2(lod) * 2.5; // over two texels of that mip level: no blocky steps
    float angle = hash(gl_FragCoord.xy) * 6.2831853;
    mat2 spin = mat2(cos(angle), -sin(angle), sin(angle), cos(angle));
    vec3 c = textureLod(uFrostTex, uv, lod).rgb;
    float weight = 1.0;
    for (int i = 0; i < 12; i++) {
        vec2 o = spin * POISSON[i] * radius * uTexel;
        float w = 1.0 - 0.5 * length(POISSON[i]);
        c += textureLod(uFrostTex, uv + o, lod).rgb * w;
        weight += w;
    }
    c /= weight;
    // Milky veil (the wake reveal) + gentle grain sell the "glass" rather than a plain blur.
    c = mix(c, vec3(0.92), 0.16 * uAmount);
    // The leaf darkens from a fifth of the way out, to black at the far edge when folded.
    float shade = hinged ? min(1.0, 2.0 * uFold * pow(clamp((edge - 0.2) / 0.8, 0.0, 1.0), 1.35)) : 0.42 * fold;
    c *= 1.0 - shade;
    c += (hash(gl_FragCoord.xy) - 0.5) * 0.035 * amount;
    float d = hash(gl_FragCoord.yx + 7.7) + hash(gl_FragCoord.xy + 3.3) - 1.0;
    // Over the sharp picture: light frost dissolves in and out rather than popping.
    fragColor = vec4(c + d / 255.0, smoothstep(0.0, 0.18, amount));
}
"""

        // A still in a plain 2D texture. Bitmap rows go downwards, GL's v upwards: flipped.
        const val POSTER_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D uPoster;
uniform vec2 uScale;
uniform vec2 uOffset;
in vec2 vUv;
out vec4 fragColor;

void main() {
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y) * uScale + uOffset;
    fragColor = vec4(texture(uPoster, uv).rgb, 1.0);
}
"""

        // Liquid Glass: the blurred composite seen through a rounded lens. Bend, dispersion
        // and the lit lip grow towards the rim; the middle stays flat and calm.
        const val GLASS_FRAGMENT = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform vec2 uSize;
uniform vec4 uRect;
uniform float uRadius;
uniform float uBevel;
uniform float uAlpha;
uniform float uDensity;
out vec4 fragColor;

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float roundRect(vec2 p, vec2 halfSize, float r) {
    vec2 q = abs(p) - halfSize + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

const vec2 TAPS[8] = vec2[8](
    vec2(-0.613, 0.354), vec2(0.233, 0.871), vec2(0.876, 0.213), vec2(0.510, -0.674),
    vec2(-0.240, -0.905), vec2(-0.912, -0.302), vec2(0.105, 0.300), vec2(-0.290, -0.180)
);

void main() {
    vec2 p = gl_FragCoord.xy;
    vec2 center = (uRect.xy + uRect.zw) * 0.5;
    vec2 halfSize = (uRect.zw - uRect.xy) * 0.5;
    float r = min(uRadius, min(halfSize.x, halfSize.y));
    vec2 rel = p - center;
    float d = roundRect(rel, halfSize, r);
    float mask = clamp(0.5 - d, 0.0, 1.0);
    if (mask <= 0.0) discard;

    vec2 n = vec2(
        roundRect(rel + vec2(1.0, 0.0), halfSize, r) - roundRect(rel - vec2(1.0, 0.0), halfSize, r),
        roundRect(rel + vec2(0.0, 1.0), halfSize, r) - roundRect(rel - vec2(0.0, 1.0), halfSize, r));
    n = n / max(length(n), 1e-4);
    float rim = 1.0 - clamp(-d / uBevel, 0.0, 1.0);   // 0 in the flat middle, 1 at the edge
    float bend = rim * rim * rim;

    // Refraction: the thick rim pulls the picture inwards like the edge of a lens.
    vec2 uv = (p - n * bend * uBevel * 0.9) / uSize;
    float lod = 2.4;
    vec2 texel = exp2(lod) * 2.0 / uSize;
    float angle = hash(p) * 6.2831853;
    mat2 spin = mat2(cos(angle), -sin(angle), sin(angle), cos(angle));
    vec3 c = textureLod(uTex, uv, lod).rgb;
    for (int i = 0; i < 8; i++) c += textureLod(uTex, uv + spin * TAPS[i] * texel * 2.5, lod).rgb;
    c /= 9.0;
    // Dispersion: red and blue bend a little differently near the rim.
    vec2 disp = n * bend * uBevel * 0.14 / uSize;
    c.r = mix(c.r, textureLod(uTex, uv - disp, lod).r, bend);
    c.b = mix(c.b, textureLod(uTex, uv + disp, lod).b, bend);

    // Vibrancy, then a smoky tint so white labels stay legible over bright skies.
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = clamp(mix(vec3(luma), c, 1.3), 0.0, 1.0);
    c = c * 0.70 + 0.035;

    // Specular lip: light from the top-left, a softer bounce on the opposite edge.
    float facing = dot(n, normalize(vec2(-0.5, 0.86)));
    float lip = smoothstep(uDensity * 2.0, 0.0, -d);
    c += lip * (max(facing, 0.0) * 0.5 + max(-facing, 0.0) * 0.18 + 0.05);
    c += bend * 0.06;

    c += (hash(p + 5.3) - 0.5) * 0.02;
    float dither = hash(p.yx + 11.1) + hash(p + 2.7) - 1.0;
    fragColor = vec4(c + dither / 255.0, mask * uAlpha);
}
"""
    }
}

/** One small thread for every renderer's "a new video frame is ready" signals. */
private object FrameSignals {
    val handler: android.os.Handler by lazy {
        val thread = android.os.HandlerThread("video-frames", android.os.Process.THREAD_PRIORITY_DISPLAY)
        thread.start()
        android.os.Handler(thread.looper)
    }
}
