package digital.anchorstudio.soundprint

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Stable storage keys. Shader indices follow the swipe order.
internal enum class AuraWorld(val label: String) {
    SILK("Silk"), INFINITY("Infinity"), PULSE("Pulse"), ECLIPSE("Eclipse"), DREAMSPACE("Dreamspace");

    fun neighbour(direction: Int) = entries[(ordinal + direction + entries.size) % entries.size]

    companion object {
        fun restore(key: String?, existing: Boolean) =
            entries.firstOrNull { it.name == key } ?: if (existing) SILK else INFINITY
    }
}

internal enum class AuraStrength(val label: String, val gain: Float) {
    GENTLE("Gentle", .58f), BALANCED("Balanced", 1f), INTENSE("Intense", 1.38f)
}

internal enum class AuraQuality(val label: String) {
    AUTO("Automatic"), EFFICIENT("Efficient"), BALANCED("Balanced"), HIGH("High")
}

internal data class AuraScene(
    val from: AuraWorld,
    val to: AuraWorld,
    val fraction: Float,
    val primary: Int,
    val secondary: Int,
    val strength: AuraStrength,
    val quality: AuraQuality,
    val reduced: Boolean,
    val orbit: Boolean,
    val playing: Boolean,
    val trackId: String
)

internal fun auraTransitionMillis(progress: Float, commit: Boolean, reduced: Boolean): Int = when {
    reduced -> 180
    !commit -> 580
    else -> (2700 - 1700 * progress).roundToInt().coerceIn(2000, 2700)
}

// Render-thread state. An item change resets the envelope, never camera position.
internal class AuraMotion {
    private var item: String? = null
    private var average = .24f
    private var fast = 0f
    private var charge = 0f
    private var previous = 0f
    private var waveStrength = 0f
    private var phase = 0.0
    private var distance = 0.0
    private var elapsed = 0.0
    private var flight = 0.0
    private var age = 2f
    private var level = 0f
    private var bass = 0f
    private var mids = 0f
    private var treble = 0f
    private var hit = 0f
    private var pan = 0f
    // u[0..6] is the shared shader interface. Filled in place for all draws.
    val uniforms = FloatArray(28)

    fun advance(scene: AuraScene, audio: AuraAnalysisSnapshot, seconds: Float) {
        if (item != scene.trackId) {
            item = scene.trackId
            average = .24f
            charge = 0f
            fast = 0f
            previous = 0f
            age = 2f
            waveStrength = 0f
            level = 0f
            bass = 0f
            mids = 0f
            treble = 0f
            hit = 0f
        }
        val dt = if (scene.playing) seconds.coerceIn(0f, .08f) else 0f
        val smooth = 1f - exp(-dt * 13f)
        val attack = 1f - exp(-dt * 47f)
        average += (audio.level - average) * (1f - exp(-dt * .23f))
        fast += (audio.level - fast) * (1f - exp(-dt * 1.5f))
        charge += ((fast - average).coerceAtLeast(0f) * 2f - charge) * dt * .9f
        val gain = (.62f / (.33f + average)).coerceIn(.72f, 1.65f)
        level += (min(1f, audio.level * gain) - level) * smooth
        bass += (min(1f, audio.bass * gain) - bass) * smooth
        mids += (min(1f, audio.mids * gain) - mids) * smooth
        treble += (min(1f, audio.treble * gain) - treble) * attack
        pan += ((if (scene.orbit) sin(audio.orbitAngle) else 0f) - pan) * smooth
        age += dt
        if (dt > 0f && audio.impact > previous + .06f && age > .18f) {
            age = 0f
            waveStrength = min(1.3f, audio.impact * gain * (1f + charge))
            charge *= .52f
        }
        if (dt > 0f) previous = audio.impact
        val peak = max(audio.impact, waveStrength * exp(-age * 5f))
        hit += (peak - hit) * (if (peak > hit) attack else smooth)
        val gainMotion = scene.strength.gain * if (scene.reduced) .32f else 1f
        val speed = dt * if (scene.reduced) .18f else 1f
        elapsed += speed
        // Infinity keeps its own time, including when it is one end of a morph.
        // Never integrate tempo, energy, DSP orbit or the current track position.
        flight += speed * (.5f + .5f * scene.strength.gain)
        phase += speed * (.23f + gainMotion * (level * .73f + bass * .46f + hit * 1.65f))
        distance += speed * (.032f + gainMotion * (.039f * level + .04f * bass + .19f * hit))
        val u = uniforms
        u[0] = scene.from.ordinal.toFloat()
        u[1] = scene.to.ordinal.toFloat()
        u[2] = scene.fraction.coerceIn(0f, 1f)
        u[3] = phase.toFloat()
        u[4] = level * gainMotion
        u[5] = bass * gainMotion
        u[6] = mids * gainMotion
        u[7] = treble * gainMotion
        u[8] = hit * gainMotion
        u[9] = distance.toFloat()
        u[10] = pan * gainMotion
        u[11] = charge * gainMotion
        colour(12, scene.primary)
        u[15] = age
        colour(16, scene.secondary)
        u[19] = waveStrength * gainMotion
        u[23] = elapsed.toFloat()
        u[25] = flight.toFloat()
    }

    private fun colour(index: Int, value: Int) {
        uniforms[index] = ((value shr 16) and 255) / 255f
        uniforms[index + 1] = ((value shr 8) and 255) / 255f
        uniforms[index + 2] = (value and 255) / 255f
    }
}

// Frame-time hysteresis avoids quality oscillation. Evaluate only submitted frames.
internal class AuraBudget {
    var tier = 1
        private set
    private var slow = 0
    private var steady = 0

    fun sample(milliseconds: Float, targetMs: Float, hot: Boolean, quality: AuraQuality) {
        val manual = quality.ordinal - 1
        if (hot || manual >= 0) {
            tier = if (hot) 0 else manual
            slow = 0
            steady = 0
            return
        }
        if (milliseconds <= 0f) return
        slow = if (milliseconds > targetMs * 1.35f) slow + 2 else max(0, slow - 1)
        steady = if (milliseconds < targetMs * 1.18f) steady + 1 else 0
        if (slow >= 18) {
            tier = max(0, tier - 1)
            slow = 0
            steady = 0
        } else if (steady >= 600 && tier == 0) {
            tier = 1
            steady = 0
        }
    }
}
