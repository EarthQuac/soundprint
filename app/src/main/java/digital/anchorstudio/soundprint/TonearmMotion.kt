package digital.anchorstudio.soundprint

/** Cueing policy shared by touch, the play button and Media3 state changes. */
internal enum class TonearmMotion {
    REST, HELD, LOWERING, CONTACT;

    fun sync(playbackRequested: Boolean): TonearmMotion = when {
        this == HELD -> HELD
        playbackRequested -> CONTACT
        this == LOWERING -> LOWERING
        else -> REST
    }

    fun canStart(sameTrack: Boolean, angle: Float, lift: Float): Boolean =
        this == LOWERING && sameTrack && lift == 0f && angle in OUTER_ANGLE..INNER_ANGLE

    companion object {
        const val PARK_ANGLE = 84f
        private const val OUTER_ANGLE = 100f
        private const val INNER_ANGLE = 119f

        // At 100..119 degrees the cartridge tip is 0.348..0.162 deck widths
        // from the spindle, inside the grooves and clear of the label.
        fun groove(position: Long, duration: Long): Float {
            val fraction = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            return OUTER_ANGLE + (INNER_ANGLE - OUTER_ANGLE) * fraction
        }

        fun release(degrees: Float): TonearmMotion = if (degrees in 98f..119.5f) LOWERING else REST
    }
}
