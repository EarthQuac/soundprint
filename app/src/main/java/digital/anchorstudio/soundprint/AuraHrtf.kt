package digital.anchorstudio.soundprint

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Directional filters for AuraOrbitAudioProcessor. Each row is one ear's response in tenths
 * of a dB, every 15 degrees from straight ahead towards that ear. Mirror for the other ear.
 *
 * Derived from Bill Gardner and Keith Martin, MIT Media Lab, HRTF Measurements of a KEMAR
 * Dummy-Head Microphone (1994), normal pinna, horizontal plane. See assets/aura-attribution.txt.
 * Average power across neighbouring directions and bands, remove common coloration, compress
 * interaural level differences to 16 dB and retain a softer rear spectral contour for music.
 * Delay is applied separately so interpolating two directions cannot cancel their wavefronts.
 */
internal object AuraHrtf {
    private val hz = intArrayOf(
        0, 500, 1000, 1500, 2100, 2700, 3400, 4300, 5300, 6400, 7500, 8500, 10500, 12500, 15000, 18000
    )
    private val levels = arrayOf(
        intArrayOf(-24, -24, -26, -25, -20, -24, -18, -19, -22, -38, -53, -54, -28, -27, -8, -12), // 0°
        intArrayOf(-24, -17, -13, -18, -5, -13, -3, -5, 0, -15, -27, -27, -4, -12, 2, 2), // 15°
        intArrayOf(-24, -13, -5, -10, 2, -4, 2, 2, 2, 0, -14, -19, 2, -14, 2, 2), // 30°
        intArrayOf(-24, -10, -2, -3, 2, 1, 2, 2, 2, 2, -3, -19, 2, -11, -19, 2), // 45°
        intArrayOf(-24, -8, -3, -1, 2, 2, 1, 2, 2, 2, 2, -7, 2, 2, -13, 2), // 60°
        intArrayOf(-24, -8, -4, -4, 2, 2, -5, 2, 2, 2, 2, 2, 2, 2, 1, 2), // 75°
        intArrayOf(-24, -7, -4, -6, -3, -2, -8, -8, 2, 2, 2, 2, 2, 2, 2, 2), // 90°
        intArrayOf(-24, -8, -3, -4, -5, -3, -8, -26, -5, 2, 2, 2, 2, 2, 2, 2), // 105°
        intArrayOf(-24, -8, -2, -1, -7, -5, -9, -38, -19, -4, 2, 2, -6, 2, 2, -12), // 120°
        intArrayOf(-24, -9, -2, -5, -15, -9, -10, -36, -32, -27, -7, 2, -19, -1, -4, -31), // 135°
        intArrayOf(-24, -12, -6, -15, -18, -14, -16, -32, -32, -49, -40, -26, -37, -18, -17, -39), // 150°
        intArrayOf(-24, -18, -14, -24, -23, -25, -23, -34, -32, -41, -54, -61, -53, -50, -50, -49), // 165°
        intArrayOf(-24, -27, -27, -29, -34, -35, -34, -41, -39, -41, -47, -58, -56, -56, -74, -71), // 180°
        intArrayOf(-24, -38, -45, -34, -52, -47, -49, -52, -49, -46, -48, -61, -59, -61, -83, -94), // 195°
        intArrayOf(-24, -47, -68, -46, -62, -69, -63, -65, -60, -55, -70, -102, -72, -95, -120, -113), // 210°
        intArrayOf(-24, -51, -84, -73, -72, -83, -86, -75, -77, -89, -135, -158, -93, -140, -164, -127), // 225°
        intArrayOf(-24, -51, -77, -95, -108, -99, -92, -86, -104, -141, -152, -146, -123, -153, -157, -162), // 240°
        intArrayOf(-24, -49, -63, -68, -96, -106, -99, -90, -110, -146, -147, -143, -156, -147, -151, -158), // 255°
        intArrayOf(-24, -48, -57, -55, -79, -84, -90, -99, -121, -147, -146, -146, -150, -145, -151, -153), // 270°
        intArrayOf(-24, -47, -58, -63, -100, -104, -99, -108, -139, -147, -149, -154, -148, -149, -159, -151), // 285°
        intArrayOf(-24, -46, -65, -86, -108, -95, -90, -106, -135, -148, -155, -167, -149, -151, -117, -150), // 300°
        intArrayOf(-24, -44, -73, -74, -78, -73, -86, -100, -107, -151, -163, -134, -137, -111, -84, -119), // 315°
        intArrayOf(-24, -39, -67, -47, -63, -59, -66, -69, -78, -111, -142, -119, -101, -80, -65, -83), // 330°
        intArrayOf(-24, -32, -46, -33, -44, -39, -41, -37, -50, -71, -96, -93, -66, -55, -39, -49), // 345°
    )

    /** Build short minimum-phase FIRs at the actual PCM rate, never in the sample loop. */
    fun filters(rate: Int): Array<FloatArray> {
        val taps = (rate * .001).roundToInt().coerceIn(16, 80)
        val cosine = DoubleArray(2 * taps) { cos(PI * it / taps) }
        val spectrum = DoubleArray(taps + 1)
        val cepstrum = DoubleArray(taps)
        val response = DoubleArray(taps)
        return Array(levels.size) { direction ->
            val row = levels[direction]
            var band = 0
            for (bin in 0..taps) {
                val frequency = (bin * .5 * rate / taps).coerceAtMost(hz.last().toDouble())
                while (frequency > hz[band + 1]) band++
                val fraction = (frequency - hz[band]) / (hz[band + 1] - hz[band])
                spectrum[bin] = (row[band] + fraction * (row[band + 1] - row[band])) * (ln(10.0) / 200)
            }

            // Inverse real transform of log magnitude. Fold negative times onto positive
            // times, then exponentiate by recurrence to put the direct arrival at tap zero.
            for (n in 0 until taps) {
                var sum = (spectrum[0] + (if (n % 2 == 0) spectrum[taps] else -spectrum[taps])) * .5
                for (k in 1 until taps) sum += spectrum[k] * cosine[(n * k) % cosine.size]
                cepstrum[n] = sum * (if (n == 0) 1.0 else 2.0) / taps
            }
            response[0] = exp(cepstrum[0])
            for (n in 1 until taps) {
                var sum = 0.0
                for (k in 1..n) sum += k * cepstrum[k] * response[n - k]
                response[n] = sum / n
            }
            // Taper the tail and restore the common DC gain without scaling the treble.
            for (n in taps / 2 until taps) {
                response[n] *= .5 + .5 * cos(PI * (n - taps / 2) / (taps - 1 - taps / 2))
            }
            val correction = (exp(spectrum[0]) - response.sum()) / taps
            FloatArray(taps) { n ->
                (response[n] + correction * (1.0 + cos(PI * n / (taps - 1)))).toFloat()
            }
        }
    }
}
