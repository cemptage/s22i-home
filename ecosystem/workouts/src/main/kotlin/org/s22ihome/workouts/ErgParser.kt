package org.s22ihome.workouts

import kotlin.math.abs

/**
 * ERG (absolute watts) and MRC (% of FTP) files, as used by TrainerRoad, Golden Cheetah,
 * PerfPRO and CycleOps:
 *
 * ```
 * [COURSE HEADER]
 * DESCRIPTION = Sweet spot
 * FILE NAME = sst
 * FTP = 250                    (ERG only; used to convert watts to % FTP)
 * MINUTES WATTS                (or MINUTES PERCENT for .mrc)
 * [END COURSE HEADER]
 * [COURSE DATA]
 * 0.00   100
 * 10.00  200                   ← a ramp from 100 to 200 W over 10 minutes
 * 10.00  250                   ← same time twice = a step change
 * 20.00  250
 * [END COURSE DATA]
 * ```
 *
 * Each consecutive pair of points becomes one step (steady when both powers match, a ramp
 * otherwise). ERG files without an FTP line are converted with [defaultFtpWatts], so the
 * workout still plays at the original wattages for a rider at that FTP.
 */
object ErgParser {

    fun parse(text: String, fallbackName: String = "Workout", defaultFtpWatts: Int = 250): BikeWorkout {
        val lines = text.trimStart('﻿').lines().map { it.trim() }
        var section = ""
        var name: String? = null
        var description = ""
        var ftp: Double? = null
        var percent: Boolean? = null
        val points = mutableListOf<Pair<Double, Double>>() // minutes, value

        for (line in lines) {
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            if (line.startsWith("[")) {
                section = line.uppercase()
                continue
            }
            when {
                section.startsWith("[COURSE HEADER") -> {
                    val upper = line.uppercase()
                    if ('=' in line) {
                        val key = line.substringBefore('=').trim().uppercase()
                        val value = line.substringAfter('=').trim()
                        when (key) {
                            "DESCRIPTION" -> description = value
                            "FILE NAME" -> name = value.substringBeforeLast('.')
                            "FTP" -> ftp = value.toDoubleOrNull()
                        }
                    } else if (upper.contains("PERCENT")) {
                        percent = true
                    } else if (upper.contains("WATTS")) {
                        percent = false
                    }
                }
                section.startsWith("[COURSE DATA") -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size < 2) continue
                    val minutes = parts[0].toDoubleOrNull() ?: throw WorkoutParseException("Bad time \"${parts[0]}\"")
                    val value = parts[1].toDoubleOrNull() ?: throw WorkoutParseException("Bad power \"${parts[1]}\"")
                    if (points.isNotEmpty() && minutes < points.last().first - 1e-9) {
                        throw WorkoutParseException("Times go backwards at $minutes min")
                    }
                    points += minutes to value
                }
                // [COURSE TEXT] and anything else: ignored
            }
        }
        if (points.size < 2) throw WorkoutParseException("No [COURSE DATA] points")
        val isPercent = percent ?: throw WorkoutParseException("Header must say MINUTES WATTS or MINUTES PERCENT")
        val ftpWatts = ftp ?: defaultFtpWatts.toDouble()
        fun toFraction(v: Double) = if (isPercent) v / 100.0 else v / ftpWatts

        val steps = mutableListOf<WorkoutStep>()
        for (i in 0 until points.size - 1) {
            val (t0, v0) = points[i]
            val (t1, v1) = points[i + 1]
            val seconds = Math.round((t1 - t0) * 60).toInt()
            if (seconds <= 0) continue // step change: two points at the same time
            val start = toFraction(v0)
            val end = toFraction(v1)
            val prev = steps.lastOrNull()
            // Merge runs of identical steady points (common in exported files).
            if (prev != null && !prev.isRamp && start == end && prev.startFtp != null && abs(prev.startFtp - start) < 1e-9) {
                steps[steps.lastIndex] = prev.copy(durationSeconds = prev.durationSeconds + seconds)
            } else {
                steps += WorkoutStep(seconds, start, end)
            }
        }
        return BikeWorkout(name = name?.takeIf { it.isNotBlank() } ?: fallbackName, steps = steps, description = description)
    }
}
