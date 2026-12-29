package digital.anchorstudio.soundprint

import android.content.res.AssetManager
import android.opengl.GLES20.*
import android.opengl.GLES30.GL_R8
import android.opengl.GLES30.GL_RED
import android.opengl.GLES30.GL_RGBA8
import android.opengl.GLES30.glDrawArraysInstanced
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * All objects belong to one private EGL context. Its destruction releases the
 * entire graph, including any partial allocations after a failed initialization.
 * No vertex uploads, readbacks, shader compilation or location lookups per frame.
 */
internal class AuraRenderer(assets: AssetManager) {
    private fun read(assets: AssetManager, name: String) =
        assets.open("aura/$name.glsl").bufferedReader().use { it.readText() }

    private val header = read(assets, "common")
    private val screen = header + read(assets, "screen")
    private val contours = Program(header + read(assets, "contour"), header + read(assets, "line"))
    private val dust = Program(header + read(assets, "dust"), header + read(assets, "star"))
    private val blur = Program(screen, header + read(assets, "blur"), "field")
    private val fog = Program(screen, header + read(assets, "fog"), "grain")
    private val light = Program(screen, header + read(assets, "light"), "field", "halo", "bloom", "atmosphere")
    private val layers = Array(6) { Layer() }
    private val noise = IntArray(1)
    private val motion = AuraMotion()

    init {
        val random = Random(37929)
        val pixels = ByteBuffer.allocateDirect(256 * 256)
        repeat(256 * 256) { pixels.put(random.nextInt(256).toByte()) }
        pixels.rewind()
        glGenTextures(1, noise, 0)
        glBindTexture(GL_TEXTURE_2D, noise[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, 256, 256, 0, GL_RED, GL_UNSIGNED_BYTE, pixels)
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_DITHER)
        glBlendFunc(GL_ONE, GL_ONE)
        glClearColor(0f, 0f, 0f, 1f)
        check(glGetError() == GL_NO_ERROR) { "Failed to initialize Aura pipeline" }
    }

    fun draw(scene: AuraScene, width: Int, height: Int, tier: Int, dt: Float, intro: Float) {
        val scale = when (tier) { 0 -> .62f; 1 -> .78f; else -> 1f }
        val cap = when (tier) { 0 -> 960; 1 -> 1440; else -> 2160 }
        val ratio = min(scale, cap.toFloat() / max(width, height))
        val w = (width * ratio).toInt().coerceAtLeast(16)
        val h = (height * ratio).toInt().coerceAtLeast(16)
        val segments = when (tier) { 0 -> 160; 1 -> 256; else -> 384 }
        val rings = when (tier) { 0 -> 34; 1 -> 68; else -> 119 }
        val motes = when (tier) { 0 -> 900; 1 -> 2400; else -> 5200 }

        motion.advance(scene, AuraAnalysisStore.snapshot, dt)
        val u = motion.uniforms
        u[20] = w.toFloat()
        u[21] = h.toFloat()
        u[22] = rings.toFloat()
        u[24] = segments.toFloat()
        u[25] = motes.toFloat()
        u[26] = ratio
        u[27] = 0f
        u[28] = intro
        layers[0].target(w, h)
        glClear(GL_COLOR_BUFFER_BIT)
        glEnable(GL_BLEND)
        if (scene.from != AuraWorld.DREAMSPACE || scene.to != AuraWorld.DREAMSPACE) {
            contours.use(u)
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, (segments + 1) * 2, rings)
            if (scene.from == AuraWorld.INFINITY || scene.to == AuraWorld.INFINITY) {
                u[27] = 1f
                u[22] = 17f
                contours.use(u)
                glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, (segments + 1) * 2, 17)
            }
        }
        dust.use(u)
        glDrawArrays(GL_POINTS, 0, motes)
        glDisable(GL_BLEND)

        // Separable scales of the same light field, never two full scene renders.
        blur.use(u)
        for (i in 1..4) {
            layers[i].target(w shr i, h shr i)
            bind(0, layers[i - 1].texture)
            quad()
        }
        layers[5].target(w / 4, h / 4)
        fog.use(u)
        bind(0, noise[0])
        quad()

        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        light.use(u)
        bind(0, layers[0].texture)
        bind(1, layers[2].texture)
        bind(2, layers[4].texture)
        bind(3, layers[5].texture)
        quad()
        glActiveTexture(GL_TEXTURE0)
    }

    private fun quad() = glDrawArrays(GL_TRIANGLES, 0, 3)

    private fun bind(unit: Int, texture: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, texture)
    }

    private class Layer {
        private val ids = IntArray(2)
        private var width = 0
        private var height = 0
        val texture get() = ids[0]

        init {
            glGenTextures(1, ids, 0)
            glGenFramebuffers(1, ids, 1)
        }

        fun target(w: Int, h: Int) {
            glBindFramebuffer(GL_FRAMEBUFFER, ids[1])
            if (width != w || height != h) {
                glBindTexture(GL_TEXTURE_2D, texture)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
                check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
                width = w
                height = h
            }
            glViewport(0, 0, w, h)
        }
    }

    private class Program(vertex: String, fragment: String, vararg samplers: String) {
        private val program = glCreateProgram()
        private val uniforms: Int

        init {
            attach(GL_VERTEX_SHADER, vertex)
            attach(GL_FRAGMENT_SHADER, fragment)
            glLinkProgram(program)
            val ok = IntArray(1)
            glGetProgramiv(program, GL_LINK_STATUS, ok, 0)
            check(ok[0] == GL_TRUE) { glGetProgramInfoLog(program) }
            glUseProgram(program)
            uniforms = glGetUniformLocation(program, "u[0]")
            for (i in samplers.indices) glUniform1i(glGetUniformLocation(program, samplers[i]), i)
        }

        private fun attach(type: Int, source: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            val ok = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }

        fun use(values: FloatArray) {
            glUseProgram(program)
            if (uniforms >= 0) glUniform4fv(uniforms, 8, values, 0)
        }
    }
}
