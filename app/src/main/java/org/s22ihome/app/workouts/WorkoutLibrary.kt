package org.s22ihome.app.workouts

import android.content.Context
import org.s22ihome.workouts.BikeWorkout
import org.s22ihome.workouts.BuiltInWorkouts
import org.s22ihome.workouts.WorkoutFiles
import java.io.File

/**
 * Built-in workouts plus any .zwo / .erg / .mrc files in the app's workouts folder:
 *
 * ```
 * adb push "Sweet Spot.zwo" /sdcard/Android/data/com.nettarion.hyperborea/files/workouts/
 * ```
 *
 * (No storage permission needed: it's the app's own external files dir.)
 */
object WorkoutLibrary {

    sealed interface Entry {
        val title: String
        data class Ready(val workout: BikeWorkout, val fromFile: Boolean) : Entry {
            override val title get() = workout.name
        }
        data class Broken(val fileName: String, val error: String) : Entry {
            override val title get() = fileName
        }
    }

    fun folder(context: Context): File =
        (context.getExternalFilesDir("workouts") ?: File(context.filesDir, "workouts")).also { it.mkdirs() }

    fun load(context: Context): List<Entry> {
        val files = folder(context).listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in WorkoutFiles.extensions }
            .sortedBy { it.name.lowercase() }
            .map { f ->
                try {
                    Entry.Ready(WorkoutFiles.parse(f.name, f.readText()), fromFile = true)
                } catch (e: Exception) {
                    Entry.Broken(f.name, e.message ?: "Couldn't read")
                }
            }
        return BuiltInWorkouts.all.map { Entry.Ready(it, fromFile = false) } + files
    }
}
