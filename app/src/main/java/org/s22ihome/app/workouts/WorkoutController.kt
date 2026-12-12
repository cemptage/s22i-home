package org.s22ihome.app.workouts

import android.content.Context
import android.os.SystemClock
import com.nettarion.hyperborea.HyperboreaService
import com.nettarion.hyperborea.core.AppLogger
import com.nettarion.hyperborea.core.adapter.HardwareAdapter
import com.nettarion.hyperborea.core.model.DeviceCommand
import com.nettarion.hyperborea.core.orchestration.Orchestrator
import com.nettarion.hyperborea.core.orchestration.OrchestratorState
import com.nettarion.hyperborea.core.profile.ProfileRepository
import com.nettarion.hyperborea.program.ProgramCues
import com.nettarion.hyperborea.startHyperboreaService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.s22ihome.workouts.BikeWorkout
import org.s22ihome.workouts.PlayerEvent
import org.s22ihome.workouts.PlayerState
import org.s22ihome.workouts.PlayerStatus
import org.s22ihome.workouts.WorkoutPlayer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays a structured bike workout by holding the bike at target watts (ERG).
 *
 * - Starts the ride if one isn't running.
 * - The workout clock only runs while the ride is Running *and* the rider is pedalling;
 *   stop pedalling for [IDLE_PAUSE_MS] and it pauses, start again and it carries on.
 * - Free-ride steps (and the end) hand control back by writing a resistance level, which
 *   exits ERG on both FitPro protocol versions. A 0 W target is never sent: on the S22i it
 *   latches the brake at maximum.
 *
 * Don't run this while Zwift or another app is controlling the bike — both would send targets.
 */
@Singleton
class WorkoutController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: Orchestrator,
    private val hardware: HardwareAdapter,
    private val profiles: ProfileRepository,
    private val cues: ProgramCues,
    private val scope: CoroutineScope,
    private val logger: AppLogger,
) {
    private val _state = MutableStateFlow<PlayerState?>(null)
    /** Null when no workout is loaded. Stays on the finished state until [dismiss] or a new start. */
    val state: StateFlow<PlayerState?> = _state.asStateFlow()

    private val mutex = Mutex()
    private var player: WorkoutPlayer? = null
    private var job: Job? = null
    private var ergActive = false

    fun ftpWatts(): Int = profiles.activeProfile.value?.ftpWatts?.takeIf { it in 50..600 } ?: DEFAULT_FTP
    fun hasFtpSet(): Boolean = profiles.activeProfile.value?.ftpWatts?.let { it in 50..600 } == true

    fun start(workout: BikeWorkout) {
        scope.launch {
            mutex.withLock {
                stopLocked(releaseBike = false)
                val p = WorkoutPlayer(workout, ftpWatts())
                player = p
                _state.value = p.state
                logger.i(TAG, "Workout \"${workout.name}\" at FTP ${ftpWatts()} W")
            }
            if (orchestrator.state.value !is OrchestratorState.Running) {
                context.startHyperboreaService(HyperboreaService.ACTION_ACTIVATE)
            }
            job = scope.launch { runLoop() }
        }
    }

    fun stop() {
        scope.launch { mutex.withLock { stopLocked(releaseBike = true); _state.value = null } }
    }

    fun dismiss() {
        if (_state.value?.status == PlayerStatus.FINISHED) _state.value = null
    }

    fun skipStep() = withPlayer { it.skipStep() }

    fun harder() = withPlayer { it.adjustIntensity(+0.05) }

    fun easier() = withPlayer { it.adjustIntensity(-0.05) }

    private fun withPlayer(action: (WorkoutPlayer) -> List<PlayerEvent>) {
        scope.launch {
            mutex.withLock {
                val p = player ?: return@withLock
                apply(action(p))
                _state.value = p.state
            }
        }
    }

    private suspend fun runLoop() {
        var last = SystemClock.elapsedRealtime()
        var lastPedalAt = 0L
        var started = false
        while (scope.isActive) {
            delay(TICK_MS)
            val now = SystemClock.elapsedRealtime()
            // Clamp: a long gap (device asleep, GC pause) must not skip whole steps.
            val delta = (now - last).coerceIn(0, 2 * TICK_MS)
            last = now
            mutex.withLock {
                val p = player ?: return
                val riding = orchestrator.state.value is OrchestratorState.Running
                val cadence = hardware.exerciseData.value?.cadence ?: 0
                if (cadence > 0) lastPedalAt = now
                val pedalling = now - lastPedalAt < IDLE_PAUSE_MS

                when {
                    !started && riding && pedalling -> { started = true; apply(p.start()) }
                    !started -> Unit // waiting for the ride to start and the first pedal stroke
                    p.state.status == PlayerStatus.RUNNING && (!riding || !pedalling) -> p.pause()
                    p.state.status == PlayerStatus.PAUSED && riding && pedalling -> apply(p.resume())
                    p.state.status == PlayerStatus.RUNNING -> apply(p.tick(delta))
                }
                _state.value = p.state
                if (p.state.status == PlayerStatus.FINISHED) {
                    logger.i(TAG, "Workout finished")
                    player = null
                    return
                }
            }
        }
    }

    /** Sends player events to the bike. Called with [mutex] held. */
    private suspend fun apply(events: List<PlayerEvent>) {
        for (e in events) when (e) {
            is PlayerEvent.Target -> {
                val watts = e.watts
                if (watts != null && watts > 0) {
                    send(DeviceCommand.SetTargetPower(watts))
                    ergActive = true
                } else {
                    releaseErg()
                }
            }
            is PlayerEvent.Countdown -> cues.play(e.seconds)
            is PlayerEvent.StepChanged -> if (e.index > 0) cues.play(0)
            PlayerEvent.Finished -> cues.play(0)
        }
    }

    private suspend fun releaseErg() {
        if (!ergActive) return
        ergActive = false
        send(DeviceCommand.SetErgMode(false)) // V1; ignored on V2
        // Writing a resistance exits ERG on both protocol versions and leaves the bike rideable.
        val current = hardware.exerciseData.value?.resistance?.takeIf { it > 0 } ?: FREE_RIDE_RESISTANCE
        send(DeviceCommand.SetResistance(current))
    }

    private suspend fun stopLocked(releaseBike: Boolean) {
        job?.cancel()
        job = null
        player = null
        if (releaseBike) releaseErg()
        cues.stop()
    }

    private suspend fun send(command: DeviceCommand) {
        try {
            hardware.sendCommand(command)
        } catch (e: Exception) {
            logger.e(TAG, "Couldn't send $command", e)
        }
    }

    private companion object {
        const val TAG = "Hyperborea.Workout"
        const val TICK_MS = 1000L
        const val IDLE_PAUSE_MS = 3000L
        const val DEFAULT_FTP = 200
        const val FREE_RIDE_RESISTANCE = 8
    }
}
