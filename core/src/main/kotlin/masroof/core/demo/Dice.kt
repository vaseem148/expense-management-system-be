package masroof.core.demo

import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Chance that always comes out the same: the same words give the same numbers, in every run and on every computer. Every question has dice of its
 * own ("lunch", a person, a day), so a new question somewhere does not change the answers everywhere else.
 */
internal class Dice private constructor(
    private var state: Long,
) {
    /** From 0 up to, but not including, `bound`. */
    fun below(bound: Int): Int = Math.floorMod(next(), bound.toLong()).toInt()

    /** Both ends included. */
    fun between(
        from: Int,
        to: Int,
    ): Int = from + below(to - from + 1)

    /** From 0 to 1, never quite 1. */
    fun share(): Double = (next() ushr 11).toDouble() / (1L shl 53)

    fun chance(percent: Int): Boolean = below(100) < percent

    fun <T> one(of: List<T>): T = of[below(of.size)]

    /** An id that sorts by this moment, like the ones that the database and the app make (version 7). */
    fun id(at: Instant): Uuid =
        Uuid.fromLongs(
            (at.toEpochMilliseconds() shl 16) or 0x7000L or (next() and 0xFFFL),
            (next() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE,
        )

    private fun next(): Long {
        state += STEP
        return mix(state)
    }

    companion object {
        // The steps of SplitMix64.
        private const val STEP = -0x61c8864680b583ebL

        fun of(
            seed: Long,
            vararg about: Any,
        ): Dice =
            Dice(
                about.fold(mix(seed)) { sum, word ->
                    mix(word.toString().fold(sum) { bits, letter -> bits * 31 + letter.code })
                },
            )

        private fun mix(value: Long): Long {
            var bits = value
            bits = (bits xor (bits ushr 30)) * -0x40a7b892e31b1a47L
            bits = (bits xor (bits ushr 27)) * -0x6b2fb644ecceee15L
            return bits xor (bits ushr 31)
        }
    }
}
