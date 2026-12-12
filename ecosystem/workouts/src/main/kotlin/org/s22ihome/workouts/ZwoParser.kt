package org.s22ihome.workouts

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Zwift workout files (.zwo). The format is informal; this follows what Zwift, TrainerRoad
 * exports and whatsonzwift.com produce:
 *
 * ```
 * <workout_file><name>…</name><description>…</description>
 *   <workout>
 *     <Warmup Duration="600" PowerLow="0.25" PowerHigh="0.75"/>
 *     <SteadyState Duration="300" Power="0.88" Cadence="90"/>
 *     <IntervalsT Repeat="5" OnDuration="60" OffDuration="60" OnPower="1.2" OffPower="0.5"/>
 *     <Ramp Duration="120" PowerLow="0.5" PowerHigh="1.0"/>
 *     <FreeRide Duration="600"/>
 *     <Cooldown Duration="300" PowerLow="0.7" PowerHigh="0.3"/>
 *   </workout>
 * </workout_file>
 * ```
 *
 * Power values are fractions of FTP. Some files use percentages (e.g. 88); values above 5 are
 * read as percentages. Run-only elements (pace, `<TextEvent>`) are ignored.
 */
object ZwoParser {

    fun parse(xml: String, fallbackName: String = "Workout"): BikeWorkout {
        val doc = try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = false
            f.isExpandEntityReferences = false
            // No DTDs or external entities: workout files come from the internet.
            listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
            ).forEach { (feature, value) -> runCatching { f.setFeature(feature, value) } }
            f.newDocumentBuilder().parse(InputSource(StringReader(xml.trimStart('﻿'))))
        } catch (e: Exception) {
            throw WorkoutParseException("Not a valid .zwo file: ${e.message}", e)
        }
        val root = doc.documentElement
        if (root.tagName != "workout_file") throw WorkoutParseException("Not a .zwo file (root is <${root.tagName}>)")

        val name = root.childText("name")?.takeIf { it.isNotBlank() } ?: fallbackName
        val workoutEl = root.children().firstOrNull { it.tagName == "workout" }
            ?: throw WorkoutParseException("No <workout> element")

        val steps = mutableListOf<WorkoutStep>()
        for (el in workoutEl.children()) {
            steps += when (el.tagName.lowercase()) {
                "steadystate", "solidstate" -> listOf(
                    WorkoutStep(el.duration(), el.power("Power"), label = "Steady", cadence = el.cadence()),
                )
                "warmup", "cooldown", "ramp" -> {
                    val low = el.power("PowerLow")
                    val high = el.power("PowerHigh")
                    val label = when (el.tagName.lowercase()) { "warmup" -> "Warm-up"; "cooldown" -> "Cool-down"; else -> "Ramp" }
                    listOf(WorkoutStep(el.duration(), low, high, label, el.cadence()))
                }
                "intervalst" -> {
                    val repeat = el.intAttr("Repeat")?.coerceIn(1, 200) ?: 1
                    val onDur = el.intAttr("OnDuration") ?: throw WorkoutParseException("IntervalsT without OnDuration")
                    val offDur = el.intAttr("OffDuration") ?: throw WorkoutParseException("IntervalsT without OffDuration")
                    val on = el.power("OnPower")
                    val off = el.power("OffPower")
                    val onCad = el.intAttr("Cadence")
                    val offCad = el.intAttr("CadenceResting")
                    (1..repeat).flatMap { i ->
                        listOfNotNull(
                            WorkoutStep(onDur, on, label = "Interval $i/$repeat", cadence = onCad),
                            if (offDur > 0) WorkoutStep(offDur, off, label = "Recover $i/$repeat", cadence = offCad) else null,
                        )
                    }
                }
                "freeride", "maxeffort" -> listOf(
                    WorkoutStep(el.duration(), null, label = if (el.tagName.equals("maxeffort", true)) "Max effort" else "Free ride"),
                )
                else -> emptyList() // textevent, pace-only run elements, unknown tags
            }
        }
        if (steps.isEmpty()) throw WorkoutParseException("\"$name\" has no bike steps")
        return BikeWorkout(
            name = name,
            steps = steps,
            description = root.childText("description").orEmpty().trim(),
            author = root.childText("author")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun Element.children(): List<Element> {
        val out = ArrayList<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let { out += it }
        return out
    }

    private fun Element.childText(tag: String): String? = children().firstOrNull { it.tagName == tag }?.textContent

    private fun Element.attr(name: String): String? =
        // Attribute case varies between exporters (Duration / duration).
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { it.nodeName.equals(name, ignoreCase = true) }?.nodeValue?.trim()

    private fun Element.intAttr(name: String): Int? = attr(name)?.toDoubleOrNull()?.toInt()

    private fun Element.duration(): Int {
        val d = intAttr("Duration") ?: throw WorkoutParseException("<$tagName> has no Duration")
        if (d <= 0) throw WorkoutParseException("<$tagName> has Duration $d")
        return d
    }

    private fun Element.cadence(): Int? = intAttr("Cadence")

    private fun Element.power(name: String): Double {
        val raw = attr(name)?.toDoubleOrNull() ?: throw WorkoutParseException("<$tagName> has no $name")
        val fraction = if (raw > 5.0) raw / 100.0 else raw
        if (fraction < 0 || fraction > WorkoutStep.MAX_FTP_FRACTION) throw WorkoutParseException("<$tagName> $name=$raw is out of range")
        return fraction
    }
}
