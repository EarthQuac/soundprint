package digital.anchorstudio.soundprint

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.Log
import android.view.Choreographer
import android.view.TextureView
import kotlin.math.min

/** TextureView composites below the existing Compose controls, including during
 * artwork reveals. Each available SurfaceTexture has a single EGL owner. */
internal class AuraSurface(
    context: Context,
    private val ready: () -> Unit,
    private val failed: () -> Unit
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var session: Session? = null
    @Volatile private var scene: AuraScene? = null
    @Volatile private var foreground = false
    private var presented = false

    init { surfaceTextureListener = this }

    fun submit(value: AuraScene, resumed: Boolean) {
        if (scene == value && foreground == resumed) return
        scene = value
        foreground = resumed
        session?.request()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        presented = false
        session = Session(texture, display?.refreshRate ?: 60f).also { it.resize(width, height) }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        session?.resize(width, height)
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!presented) {
            presented = true
            ready()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val current = session ?: return true
        session = null
        current.close()
        // EGL must release its producer before the consumer is released.
        return false
    }

    private inner class Session(
        private val texture: SurfaceTexture,
        private val refresh: Float
    ) : Choreographer.FrameCallback {
        private val thread = HandlerThread("Soundprint-Aura").apply { start() }
        private val handler = Handler(thread.looper)
        private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        private val budget = AuraBudget()
        private var egl: AuraWindow? = null
        private var renderer: AuraRenderer? = null
        private var w = 0
        private var h = 0
        private var queued = false
        private var last = 0L
        private var next = 0L
        private var intro = 0f
        private var thermalAt = 0L
        private var hot = false
        private var retried = false
        private var broken = false
        @Volatile private var closed = false

        fun resize(width: Int, height: Int) {
            handler.post {
                w = width
                h = height
                next = 0L
                schedule()
            }
        }

        fun request() {
            handler.post {
                if (!foreground) {
                    last = 0L
                    next = 0L
                } else {
                    if (scene?.playing != true) next = 0L
                    schedule()
                }
            }
        }

        private fun schedule() {
            if (!closed && !queued && !broken && foreground && w > 0 && h > 0) {
                queued = true
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            queued = false
            val current = scene ?: return
            if (closed || !foreground || broken) return
            if (frameTimeNanos < next) {
                schedule()
                return
            }
            try {
                if (egl == null) {
                    val window = AuraWindow()
                    egl = window
                    window.open(texture)
                    renderer = AuraRenderer(context.assets)
                    if (closed || !foreground) return
                }
                if (frameTimeNanos >= thermalAt) {
                    hot = power.isPowerSaveMode || (Build.VERSION.SDK_INT >= 29 &&
                        power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE)
                    thermalAt = frameTimeNanos + 3_000_000_000L
                }
                // Whole display intervals: 60/30 on 60 Hz, 45/30 on 90 Hz.
                val limit = if (budget.tier == 0 || hot || current.reduced) 30 else 60
                val hz = refresh.coerceIn(24f, 240f)
                val divisor = kotlin.math.ceil(hz / limit - .02f).toInt().coerceAtLeast(1)
                val period = (1_000_000_000.0 * divisor / hz).toLong()
                val delta = if (last == 0L) 0f else (frameTimeNanos - last) * 1e-9f
                if (current.playing || last == 0L) budget.sample(delta * 1000f, period * 1e-6f, hot, current.quality)
                val dt = if (last == 0L) .016f else delta.coerceAtMost(.08f)
                intro = if (current.reduced || !current.playing) 1f else min(1f, intro + dt * 1.12f)
                renderer!!.draw(current, w, h, budget.tier, dt, intro * intro * (3f - 2f * intro))
                if (closed) return
                egl!!.present()
                retried = false
                last = if (current.playing) frameTimeNanos else 0L
                next = frameTimeNanos + period - 1_000_000L
                if (current.playing || scene != current) schedule()
            } catch (error: Exception) {
                if (closed) return
                Log.w("SoundprintAura", "Could not present Aura frame", error)
                release()
                if (!retried) {
                    retried = true
                    schedule()
                } else {
                    broken = true
                    this@AuraSurface.post { if (session === this) failed() }
                }
            }
        }

        private fun release() {
            renderer = null
            egl?.close()
            egl = null
        }

        fun close() {
            closed = true
            handler.post {
                Choreographer.getInstance().removeFrameCallback(this)
                release()
                texture.release()
                thread.quitSafely()
            }
        }
    }
}

private class AuraWindow {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var surface = EGL14.EGL_NO_SURFACE
    private var context = EGL14.EGL_NO_CONTEXT

    fun open(texture: SurfaceTexture) {
        check(display != EGL14.EGL_NO_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val spec = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
        )
        check(EGL14.eglChooseConfig(display, spec, 0, configs, 0, 1, version, 0) && version[0] > 0)
        val config = checkNotNull(configs[0])
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT)
        surface = EGL14.eglCreateWindowSurface(display, config, texture, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE)
        check(EGL14.eglMakeCurrent(display, surface, surface, context))
    }

    fun present() {
        check(EGL14.eglSwapBuffers(display, surface)) { "EGL swap failed: ${EGL14.eglGetError()}" }
    }

    fun close() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }
}
