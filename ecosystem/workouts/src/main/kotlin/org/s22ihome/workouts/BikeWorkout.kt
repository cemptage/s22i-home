package org.s22ihome.workouts

import kotlin.math.roundToInt

/**
 * One segment of a workout. Power is a fraction of the rider's FTP (0.75 = 75 %), so the same
 * workout scales to any rider. A ramp goes linearly from [startFtp] to [endFtp]; a steady
 * step has them equal. [startFtp] null means free ride: no target, the rider picks resistance.
 */
data class WorkoutStep(
    val durationSeconds: Int,
    val startFtp: Double?,
    val endFtp: Double? = startFtp,
    val label: String? = null,
    val cadence: Int? = null,
) {
    init {
        require(durationSeconds > 0) { "Step duration must be positive" }
        require((startFtp == null) == (endFtp == null)) { "A step is either free ride or has both start and end power" }
        startFtp?.let { require(it in 0.0..MAX_FTP_FRACTION) { "Power $it× FTP is out of range" } }
        endFtp?.let { require(it in 0.0..MAX_FTP_FRACTION) { "Power $it× FTP is out of range" } }
    }

    val isFreeRide get() = startFtp == null
    val isRamp get() = startFtp != null && startFtp != endFtp

    /** Target as a fraction of FTP, [secondsIn] seconds into this step. */
    fun ftpAt(secondsIn: Double): Double? {
        val start = startFtp ?: return null
        val end = endFtp ?: return null
        val t = (secondsIn / durationSeconds).coerceIn(0.0, 1.0)
        return start + (end - start) * t
    }

    companion object {
        /** 400 % FTP — beyond any real sprint target; anything above is a parse error. */
        const val MAX_FTP_FRACTION = 4.0
    }
}

data class BikeWorkout(
    val name: String,
    val steps: List<WorkoutStep>,
    val description: String = "",
    val author: String? = null,
) {
    init {
        require(steps.isNotEmpty()) { "Workout \"$name\" has no steps" }
    }

    val totalSeconds: Int get() = steps.sumOf { it.durationSeconds }

    /** Time-weighted average intensity of the targeted parts, as a fraction of FTP. */
    val averageFtp: Double
        get() {
            val targeted = steps.filter { !it.isFreeRide }
            val secs = targeted.sumOf { it.durationSeconds }
            if (secs == 0) return 0.0
            return targeted.sumOf { ((it.startFtp!! + it.endFtp!!) / 2) * it.durationSeconds } / secs
        }

    /** Training Stress Score if ridden exactly as written (free-ride parts count as 50 % FTP). */
    val estimatedTss: Int
        get() {
            // TSS = hours × IF² × 100, using NP ≈ fourth-root mean of fourth powers per second.
            var sum4 = 0.0
            for (s in steps) for (sec in 0 until s.durationSeconds) {
                val f = s.ftpAt(sec + 0.5) ?: 0.5
                sum4 += f * f * f * f
            }
            val intensity = Math.pow(sum4 / totalSeconds, 0.25)
            return (totalSeconds / 3600.0 * intensity * intensity * 100).roundToInt()
        }

    /** Start second of each step. */
    fun stepStarts(): IntArray {
        val out = IntArray(steps.size)
        var t = 0
        steps.forEachIndexed { i, s -> out[i] = t; t += s.durationSeconds }
        return out
    }
}

class WorkoutParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Picks the parser from the file name. */
object WorkoutFiles {
    val extensions = setOf("zwo", "erg", "mrc")

    fun parse(fileName: String, text: String): BikeWorkout {
        val base = fileName.substringAfterLast('/').substringBeforeLast('.')
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "zwo" -> ZwoParser.parse(text, fallbackName = base)
            "erg", "mrc" -> ErgParser.parse(text, fallbackName = base)
            else -> throw WorkoutParseException("Unsupported workout file: $fileName (use .zwo, .erg or .mrc)")
        }
    }
}
