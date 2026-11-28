package adreno.turneler.navigation

/** Vanilla key state for one tick. A/D are signed angular acceleration, not a steering angle. */
data class BoatInput(
    val left: Boolean,
    val right: Boolean,
    val forward: Boolean,
    val backward: Boolean,
) {
    companion object {
        val RELEASED = BoatInput(false, false, false, false)
        fun steer(turn: Int, forward: Boolean = false, reverse: Boolean = false) =
            BoatInput(turn < 0, turn > 0, forward, reverse)

        // Stable solver tie order: release/bare turn, W, S. No simultaneous opposite keys.
        private val actions = (-1..1).map { turn -> listOf(steer(turn), steer(turn, forward = true), steer(turn, reverse = true)) }
        internal val guidanceActions = actions.flatten()
        internal fun actionsFor(turn: Int) = actions[turn + 1]
    }
}

