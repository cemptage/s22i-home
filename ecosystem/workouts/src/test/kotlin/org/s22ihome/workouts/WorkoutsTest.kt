package org.s22ihome.workouts

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.test.assertFailsWith

class ZwoParserTest {
    private val zwo = """
        <?xml version="1.0" encoding="UTF-8"?>
        <workout_file>
            <author>Coach</author>
            <name>Test Session</name>
            <description>Mixed</description>
            <sportType>bike</sportType>
            <workout>
                <Warmup Duration="600" PowerLow="0.25" PowerHigh="0.75"/>
                <SteadyState Duration="300" Power="0.88" Cadence="90">
                    <textevent timeoffset="10" message="Settle in"/>
                </SteadyState>
                <IntervalsT Repeat="3" OnDuration="60" OffDuration="30" OnPower="1.2" OffPower="0.5" Cadence="100"/>
                <FreeRide Duration="120" FlatRoad="1"/>
                <Cooldown duration="300" powerlow="70" powerhigh="30"/>
            </workout>
        </workout_file>
    """.trimIndent()

    @Test fun parsesAllElementTypes() {
        val w = ZwoParser.parse(zwo)
        assertThat(w.name).isEqualTo("Test Session")
        assertThat(w.author).isEqualTo("Coach")
        assertThat(w.steps).hasSize(1 + 1 + 6 + 1 + 1)
        assertThat(w.steps[0]).isEqualTo(WorkoutStep(600, 0.25, 0.75, "Warm-up"))
        assertThat(w.steps[1]).isEqualTo(WorkoutStep(300, 0.88, label = "Steady", cadence = 90))
        assertThat(w.steps[2]).isEqualTo(WorkoutStep(60, 1.2, label = "Interval 1/3", cadence = 100))
        assertThat(w.steps[3].startFtp).isEqualTo(0.5)
        assertThat(w.steps[8].isFreeRide).isTrue()
        // Percent-style values and lower-case attributes.
        assertThat(w.steps[9]).isEqualTo(WorkoutStep(300, 0.70, 0.30, "Cool-down"))
        assertThat(w.totalSeconds).isEqualTo(600 + 300 + 270 + 120 + 300)
    }

    @Test fun rejectsBrokenFiles() {
        assertFailsWith<WorkoutParseException> { ZwoParser.parse("<nope/>") }
        assertFailsWith<WorkoutParseException> { ZwoParser.parse("not xml") }
        assertFailsWith<WorkoutParseException> {
            ZwoParser.parse("<workout_file><workout><SteadyState Duration=\"60\"/></workout></workout_file>")
        }
    }

    @Test fun refusesExternalEntities() {
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
            <workout_file><name>&e;</name><workout><SteadyState Duration="60" Power="0.5"/></workout></workout_file>"""
        val result = runCatching { ZwoParser.parse(evil) }
        // Either refused outright, or parsed without pulling in the file.
        result.getOrNull()?.let { assertThat(it.name).doesNotContain("root:") }
    }
}

class ErgParserTest {
    @Test fun parsesMrcWithRampsAndSteps() {
        val mrc = """
            [COURSE HEADER]
            VERSION = 2
            UNITS = ENGLISH
            DESCRIPTION = Over-unders
            FILE NAME = overunders.mrc
            MINUTES PERCENT
            [END COURSE HEADER]
            [COURSE DATA]
            0.00	40
            10.00	75
            10.00	95
            15.00	95
            15.00	105
            17.00	105
            17.00	50
            20.00	50
            [END COURSE DATA]
        """.trimIndent()
        val w = ErgParser.parse(mrc)
        assertThat(w.name).isEqualTo("overunders")
        assertThat(w.description).isEqualTo("Over-unders")
        assertThat(w.steps).containsExactly(
            WorkoutStep(600, 0.40, 0.75),
            WorkoutStep(300, 0.95, 0.95),
            WorkoutStep(120, 1.05, 1.05),
            WorkoutStep(180, 0.50, 0.50),
        ).inOrder()
    }

    @Test fun ergWattsUseFileFtpAndMergeSteadyRuns() {
        val erg = """
            [COURSE HEADER]
            FTP = 200
            MINUTES WATTS
            [END COURSE HEADER]
            [COURSE DATA]
            0 100
            5 100
            10 100
            10 300
            11 300
            [END COURSE DATA]
        """.trimIndent()
        val w = ErgParser.parse(erg, fallbackName = "file")
        assertThat(w.name).isEqualTo("file")
        assertThat(w.steps).containsExactly(WorkoutStep(600, 0.5, 0.5), WorkoutStep(60, 1.5, 1.5)).inOrder()
    }

    @Test fun rejectsMissingUnitsOrData() {
        assertFailsWith<WorkoutParseException> { ErgParser.parse("[COURSE DATA]\n0 100\n1 100\n") }
        assertFailsWith<WorkoutParseException> { ErgParser.parse("[COURSE HEADER]\nMINUTES WATTS\n[COURSE DATA]\n") }
    }

    @Test fun pickParserByExtension() {
        assertThat(WorkoutFiles.parse("a/b/My Ride.zwo",
            "<workout_file><workout><SteadyState Duration=\"60\" Power=\"0.5\"/></workout></workout_file>").name)
            .isEqualTo("My Ride")
        assertFailsWith<WorkoutParseException> { WorkoutFiles.parse("x.fit", "") }
    }
}

class WorkoutPlayerTest {
    private val workout = BikeWorkout(
        "T",
        listOf(
            WorkoutStep(10, 0.5, 1.0, "Ramp"),   // 100 → 200 W at FTP 200
            WorkoutStep(10, 1.0, label = "Hold"), // 200 W
            WorkoutStep(5, null, label = "Free"),
        ),
    )

    private fun targets(events: List<PlayerEvent>) = events.filterIsInstance<PlayerEvent.Target>().map { it.watts }

    @Test fun startSendsFirstTarget() {
        val p = WorkoutPlayer(workout, 200)
        val ev = p.start()
        assertThat(ev.first()).isEqualTo(PlayerEvent.StepChanged(0))
        assertThat(targets(ev)).containsExactly(100)
        assertThat(p.state.status).isEqualTo(PlayerStatus.RUNNING)
    }

    @Test fun rampsInFiveWattStepsWithoutRepeats() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        val sent = mutableListOf<Int?>()
        repeat(9) { sent += targets(p.tick(1000)) }
        // 10 W/s ramp, quantised to 5 W: 110, 120 … 190 — one per second, no duplicates.
        assertThat(sent).containsExactly(110, 120, 130, 140, 150, 160, 170, 180, 190).inOrder()
    }

    @Test fun stepChangeCountdownAndFreeRide() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        val all = mutableListOf<PlayerEvent>()
        repeat(25) { all += p.tick(1000) }
        assertThat(all).contains(PlayerEvent.StepChanged(1))
        assertThat(all).contains(PlayerEvent.StepChanged(2))
        // Countdown before Hold→Free (target changes); Ramp→Hold ends at 200 == 200, no countdown there.
        val countdowns = all.filterIsInstance<PlayerEvent.Countdown>().map { it.seconds }
        assertThat(countdowns).containsAtLeast(3, 2, 1)
        // Free ride sends a null target (ERG off), and the end sends Finished.
        assertThat(targets(all)).contains(null)
        assertThat(all.last()).isEqualTo(PlayerEvent.Finished)
        assertThat(p.state.status).isEqualTo(PlayerStatus.FINISHED)
        assertThat(p.tick(1000)).isEmpty()
    }

    @Test fun pauseFreezesClockAndResumeResends() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        repeat(12) { p.tick(1000) }
        p.pause()
        assertThat(p.tick(60_000)).isEmpty()
        assertThat(p.state.elapsedSeconds).isEqualTo(12)
        assertThat(targets(p.resume())).containsExactly(200)
    }

    @Test fun intensityScalesTargets() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        repeat(11) { p.tick(1000) } // into Hold at 200 W
        assertThat(targets(p.adjustIntensity(0.05))).containsExactly(210)
        assertThat(p.state.intensityPercent).isEqualTo(105)
        p.adjustIntensity(-5.0)
        assertThat(p.state.intensityPercent).isEqualTo(50)
    }

    @Test fun skipJumpsToNextStep() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        val ev = p.skipStep()
        assertThat(ev).contains(PlayerEvent.StepChanged(1))
        assertThat(targets(ev)).containsExactly(200)
        assertThat(p.state.elapsedSeconds).isEqualTo(10)
        p.skipStep()
        val last = p.skipStep()
        assertThat(last).contains(PlayerEvent.Finished)
    }

    @Test fun stateForDisplay() {
        val p = WorkoutPlayer(workout, 200)
        p.start()
        p.tick(4000)
        val s = p.state
        assertThat(s.targetWatts).isEqualTo(140)
        assertThat(s.nextTargetWatts).isEqualTo(200)
        assertThat(s.stepRemainingSeconds).isEqualTo(6)
        assertThat(s.totalRemainingSeconds).isEqualTo(21)
        assertThat(s.stepLabel).isEqualTo("Ramp")
    }

    @Test fun clampsToBrakeLimits() {
        val easy = BikeWorkout("e", listOf(WorkoutStep(60, 0.1)))
        assertThat(targets(WorkoutPlayer(easy, 100).start())).containsExactly(WorkoutPlayer.MIN_WATTS)
    }
}

class BuiltInWorkoutsTest {
    @Test fun libraryIsSane() {
        assertThat(BuiltInWorkouts.all.map { it.name }.toSet()).hasSize(BuiltInWorkouts.all.size)
        val sst = BuiltInWorkouts.all.first { it.name.startsWith("Sweet spot") }
        assertThat(sst.totalSeconds).isEqualTo(60 * 60)
        // A sweet-spot hour lands around 70–85 TSS by any standard calculator.
        assertThat(sst.estimatedTss).isIn(com.google.common.collect.Range.closed(65, 90))
        BuiltInWorkouts.all.forEach { w ->
            val p = WorkoutPlayer(w, 250)
            p.start()
            var guard = 0
            while (p.state.status != PlayerStatus.FINISHED && guard++ < 10_000) p.tick(1000)
            assertThat(p.state.status).isEqualTo(PlayerStatus.FINISHED)
        }
    }
}
