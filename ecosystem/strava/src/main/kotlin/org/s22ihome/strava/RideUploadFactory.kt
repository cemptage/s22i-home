package org.s22ihome.strava

import com.nettarion.hyperborea.core.fitfile.FitActivityBuilder
import com.nettarion.hyperborea.core.model.Profile
import com.nettarion.hyperborea.core.model.RideSummary
import com.nettarion.hyperborea.core.model.WorkoutSample
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.roundToInt

/** Turns a saved ride into a Strava upload: FIT file plus a readable title and description. */
object RideUploadFactory {

    fun create(
        summary: RideSummary,
        samples: List<WorkoutSample>,
        profile: Profile?,
        deviceLabel: String = "NordicTrack S22i",
        timeZone: TimeZone = TimeZone.getDefault(),
    ): RideUpload = RideUpload(
        externalId = "s22ihome-${summary.startedAt}.fit",
        fitBytes = FitActivityBuilder.buildActivityFile(summary, samples, profile),
        name = title(summary.startedAt, timeZone),
        description = description(summary, deviceLabel),
    )

    fun title(startedAtMs: Long, tz: TimeZone): String {
        val hour = Calendar.getInstance(tz).apply { timeInMillis = startedAtMs }.get(Calendar.HOUR_OF_DAY)
        val part = when (hour) {
            in 5..11 -> "Morning"
            in 12..16 -> "Afternoon"
            in 17..20 -> "Evening"
            else -> "Night"
        }
        return "$part Indoor Ride"
    }

    fun description(s: RideSummary, deviceLabel: String): String {
        val parts = mutableListOf<String>()
        s.avgPower?.let { parts += "Avg $it W" }
        s.normalizedPower?.let { parts += "NP $it W" }
        s.avgCadence?.let { parts += "$it rpm" }
        s.avgResistance?.let { parts += "resistance $it" }
        s.avgIncline?.let { parts += "incline ${(it * 10).roundToInt() / 10.0}%" }
        s.trainingStressScore?.let { parts += "TSS ${it.roundToInt()}" }
        val stats = parts.joinToString(" · ")
        return listOf(stats, "Ridden on $deviceLabel").filter { it.isNotBlank() }.joinToString("\n")
    }
}
