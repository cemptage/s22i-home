package org.s22ihome.workouts

import kotlin.math.ceil
import kotlin.math.roundToInt

sealed interface PlayerEvent {
    /** Hold this many watts in ERG mode; null means free ride (ERG off, rider controls resistance). */
    data class Target(val watts: Int?) : PlayerEvent
    data class StepChanged(val index: Int) : PlayerEvent
    /** 3, 2, 1 seconds before the target changes. */
    data class Countdown(val seconds: Int) : PlayerEvent
    data object Finished : PlayerEvent
}

enum class PlayerStatus { READY, RUNNING, PAUSED, FINISHED }

/** Everything a display needs, recomputed after every call. */
data class PlayerState(
    val workoutName: String,
    val status: PlayerStatus,
    val stepIndex: Int,
    val stepCount: Int,
    val stepLabel: String?,
    val targetWatts: Int?,
    val nextTargetWatts: Int?,
    val stepRemainingSeconds: Int,
    val totalRemainingSeconds: Int,
    val elapsedSeconds: Int,
    val intensityPercent: Int,
    val cadence: Int?,
)

/**
 * Plays a [BikeWorkout] for a rider with [ftpWatts]. Pure and clock-free: the owner calls
 * [tick] with elapsed milliseconds (only while the rider is actually riding) and sends the
 * returned [PlayerEvent.Target]s to the bike.
 *
 * Ramps are sent in [RAMP_STEP_WATTS] steps so the motor board isn't flooded with 1 W changes.
 */
class WorkoutPlayer(
    val workout: BikeWorkout,
    private val ftpWatts: Int,
) {
    init {
        require(ftpWatts in 50..600) { "FTP must be between 50 and 600 W" }
    }

    private val starts = workout.stepStarts()
    private val totalMs = workout.totalSeconds * 1000L

    private var status = PlayerStatus.READY
    private var elapsedMs = 0L
    private var stepIndex = 0
    private var intensity = 1.0
    private var lastSentWatts: Int? = null
    private var sentAny = false
    private var lastCountdown: Pair<Int, Int>? = null

    var state: PlayerState = snapshot()
        private set

    fun start(): List<PlayerEvent> {
        if (status != PlayerStatus.READY) return emptyList()
        status = PlayerStatus.RUNNING
        val events = mutableListOf<PlayerEvent>(PlayerEvent.StepChanged(0))
        emitTarget(events, force = true)
        state = snapshot()
        return events
    }

    fun pause() {
        if (status == PlayerStatus.RUNNING) status = PlayerStatus.PAUSED
        state = snapshot()
    }

    /** Resuming re-sends the current target: the bike may have dropped ERG while stopped. */
    fun resume(): List<PlayerEvent> {
        if (status != PlayerStatus.PAUSED) return emptyList()
        status = PlayerStatus.RUNNING
        val events = mutableListOf<PlayerEvent>()
        emitTarget(events, force = true)
        state = snapshot()
        return events
    }

    fun tick(deltaMs: Long): List<PlayerEvent> {
        require(deltaMs >= 0)
        if (status != PlayerStatus.RUNNING) return emptyList()
        val events = mutableListOf<PlayerEvent>()
        elapsedMs += deltaMs
        if (elapsedMs >= totalMs) {
            elapsedMs = totalMs
            status = PlayerStatus.FINISHED
            stepIndex = workout.steps.lastIndex
            events += PlayerEvent.Target(null)
            events += PlayerEvent.Finished
            lastSentWatts = null
            state = snapshot()
            return events
        }
        val index = indexAt(elapsedMs)
        if (index != stepIndex) {
            stepIndex = index
            events += PlayerEvent.StepChanged(index)
            emitTarget(events, force = true)
        } else {
            emitTarget(events, force = false)
        }
        countdown(events)
        state = snapshot()
        return events
    }

    /** Jump to the start of the next step (e.g. cut a warm-up short). */
    fun skipStep(): List<PlayerEvent> {
        if (status != PlayerStatus.RUNNING && status != PlayerStatus.PAUSED) return emptyList()
        if (stepIndex == workout.steps.lastIndex) {
            elapsedMs = totalMs - 1
            return tick(1)
        }
        elapsedMs = starts[stepIndex + 1] * 1000L
        stepIndex++
        val events = mutableListOf<PlayerEvent>(PlayerEvent.StepChanged(stepIndex))
        emitTarget(events, force = true)
        state = snapshot()
        return events
    }

    /** Make the whole workout harder or easier, e.g. +0.05 = 5 % more power everywhere. */
    fun adjustIntensity(delta: Double): List<PlayerEvent> {
        intensity = (intensity + delta).coerceIn(MIN_INTENSITY, MAX_INTENSITY)
        intensity = (intensity * 100).roundToInt() / 100.0
        val events = mutableListOf<PlayerEvent>()
        if (status == PlayerStatus.RUNNING) emitTarget(events, force = false)
        state = snapshot()
        return events
    }

    private fun indexAt(ms: Long): Int {
        val sec = ms / 1000.0
        for (i in starts.indices.reversed()) if (sec >= starts[i]) return i
        return 0
    }

    private fun wattsAt(index: Int, ms: Long): Int? {
        val step = workout.steps[index]
        val fraction = step.ftpAt(ms / 1000.0 - starts[index]) ?: return null
        val raw = fraction * intensity * ftpWatts
        val quantum = if (step.isRamp) RAMP_STEP_WATTS else 1
        val q = ((raw / quantum).roundToInt() * quantum)
        return q.coerceIn(MIN_WATTS, MAX_WATTS)
    }

    private fun emitTarget(events: MutableList<PlayerEvent>, force: Boolean) {
        val watts = wattsAt(stepIndex, elapsedMs)
        if (force || !sentAny || watts != lastSentWatts) {
            events += PlayerEvent.Target(watts)
            lastSentWatts = watts
            sentAny = true
        }
    }

    private fun countdown(events: MutableList<PlayerEvent>) {
        val next = stepIndex + 1
        val boundaryMs = if (next < starts.size) starts[next] * 1000L else totalMs
        val secondsLeft = ceil((boundaryMs - elapsedMs) / 1000.0).toInt()
        if (secondsLeft !in 1..3) return
        // Only count down when something actually changes at the boundary.
        val nextWatts = if (next < starts.size) wattsAt(next, boundaryMs) else null
        val nowWatts = wattsAt(stepIndex, boundaryMs - 1)
        if (next < starts.size && nextWatts == nowWatts) return
        val key = stepIndex to secondsLeft
        if (lastCountdown != key) {
            events += PlayerEvent.Countdown(secondsLeft)
            lastCountdown = key
        }
    }

    private fun snapshot(): PlayerState {
        val step = workout.steps[stepIndex]
        val stepEndMs = (starts[stepIndex] + step.durationSeconds) * 1000L
        val next = workout.steps.getOrNull(stepIndex + 1)
        return PlayerState(
            workoutName = workout.name,
            status = status,
            stepIndex = stepIndex,
            stepCount = workout.steps.size,
            stepLabel = step.label,
            targetWatts = if (status == PlayerStatus.FINISHED) null else wattsAt(stepIndex, elapsedMs),
            nextTargetWatts = next?.let { wattsAt(stepIndex + 1, starts[stepIndex + 1] * 1000L) },
            stepRemainingSeconds = ceil((stepEndMs - elapsedMs) / 1000.0).toInt().coerceAtLeast(0),
            totalRemainingSeconds = ceil((totalMs - elapsedMs) / 1000.0).toInt().coerceAtLeast(0),
            elapsedSeconds = (elapsedMs / 1000).toInt(),
            intensityPercent = (intensity * 100).roundToInt(),
            cadence = step.cadence,
        )
    }

    companion object {
        const val RAMP_STEP_WATTS = 5
        /** Below this the S22i's eddy-current brake can't hold ERG meaningfully. */
        const val MIN_WATTS = 30
        const val MAX_WATTS = 1500
        const val MIN_INTENSITY = 0.5
        const val MAX_INTENSITY = 1.5
    }
}
