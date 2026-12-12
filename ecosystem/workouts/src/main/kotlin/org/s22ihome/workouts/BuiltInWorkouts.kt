package org.s22ihome.workouts

/** A starter library. Classic, widely used session shapes, written out here (no third-party files). */
object BuiltInWorkouts {

    private fun steady(min: Double, ftp: Double, label: String, cadence: Int? = null) =
        WorkoutStep((min * 60).toInt(), ftp, label = label, cadence = cadence)

    private fun ramp(min: Double, from: Double, to: Double, label: String) =
        WorkoutStep((min * 60).toInt(), from, to, label)

    private fun intervals(n: Int, onSec: Int, on: Double, offSec: Int, off: Double): List<WorkoutStep> =
        (1..n).flatMap {
            listOf(
                WorkoutStep(onSec, on, label = "Interval $it/$n"),
                WorkoutStep(offSec, off, label = "Recover $it/$n"),
            )
        }

    val all: List<BikeWorkout> = listOf(
        BikeWorkout(
            "Recovery spin · 30 min",
            listOf(ramp(5.0, 0.40, 0.55, "Warm-up"), steady(20.0, 0.55, "Easy", 90), ramp(5.0, 0.55, 0.40, "Cool-down")),
            "Very easy. Legs moving, nothing more.",
        ),
        BikeWorkout(
            "Endurance · 60 min",
            listOf(ramp(10.0, 0.45, 0.68, "Warm-up"), steady(45.0, 0.68, "Endurance", 88), ramp(5.0, 0.68, 0.45, "Cool-down")),
            "Zone 2 aerobic base.",
        ),
        BikeWorkout(
            "Sweet spot · 2×20",
            listOf(ramp(10.0, 0.45, 0.75, "Warm-up")) +
                listOf(steady(20.0, 0.90, "Sweet spot 1/2", 90), steady(5.0, 0.55, "Recover"), steady(20.0, 0.90, "Sweet spot 2/2", 90)) +
                listOf(ramp(5.0, 0.60, 0.40, "Cool-down")),
            "Two 20-minute blocks at 90 % FTP. The best time-to-fitness ratio there is.",
        ),
        BikeWorkout(
            "Threshold · 3×10",
            listOf(ramp(10.0, 0.45, 0.80, "Warm-up")) +
                (1..3).flatMap { listOf(steady(10.0, 1.00, "Threshold $it/3", 92), steady(4.0, 0.55, "Recover")) } +
                listOf(ramp(6.0, 0.55, 0.40, "Cool-down")),
            "Three 10-minute efforts at FTP.",
        ),
        BikeWorkout(
            "VO2 max · 5×3",
            listOf(ramp(10.0, 0.45, 0.80, "Warm-up"), steady(3.0, 0.55, "Settle")) +
                intervals(5, 180, 1.18, 180, 0.50) +
                listOf(ramp(8.0, 0.55, 0.40, "Cool-down")),
            "Hard. Five 3-minute efforts at 118 % FTP.",
        ),
        BikeWorkout(
            "Sprints · 8×30 s",
            listOf(ramp(10.0, 0.45, 0.75, "Warm-up")) +
                intervals(8, 30, 1.50, 90, 0.50) +
                listOf(ramp(8.0, 0.55, 0.40, "Cool-down")),
            "Short, sharp efforts. ERG holds 150 % — spin fast.",
        ),
        BikeWorkout(
            "Ramp test (FTP estimate)",
            listOf(steady(5.0, 0.40, "Warm-up")) +
                // +20 W/min style ramp expressed against a 250 W reference: 1-minute steps of +8 % FTP.
                (0 until 25).map { WorkoutStep(60, 0.40 + 0.08 * it, label = "Step ${it + 1}") } +
                listOf(steady(5.0, 0.35, "Cool-down")),
            "Ride until you can't hold the target, then press Stop. FTP ≈ 75 % of your best 1-minute power.",
        ),
    )
}
