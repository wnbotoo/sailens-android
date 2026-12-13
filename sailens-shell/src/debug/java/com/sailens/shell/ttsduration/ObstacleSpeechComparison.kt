package com.sailens.shell.ttsduration

import com.sailens.guidance.model.common.EventPriority
import com.sailens.shell.device.SceneEventText
import com.sailens.shell.device.SceneEventTextResolver
import java.util.Locale

internal enum class DurationSet { GUIDANCE, QUICK, OBSTACLES }

/** Compare two wordings under the same engine. The controls never enter the live resolver. */
internal object ObstacleSpeechComparison {
    private enum class Case(val near: Boolean, val critical: Boolean) {
        PLAIN(false, false),
        CRITICAL(false, true),
        NEAR(true, false),
        BOTH(true, true),
    }

    private class Control(
        val key: String,
        val zh: String,
        val en: String,
        vararg val quick: Case,
    )

    // Stable order for the sentence numbers in the measurements. These are the literal comparison
    // phrases, including singular nouns on some pairs of zones. New wording comes from resources.
    private val controls = listOf(
        Control("event_obstacle_center_person", "前方有行人", "Person ahead", Case.PLAIN, Case.CRITICAL, Case.BOTH),
        Control("event_obstacle_center_vehicle", "前方有车辆", "Vehicle ahead", Case.CRITICAL),
        Control("event_obstacle_center", "前方有障碍", "Obstacle ahead", Case.BOTH),
        Control("event_obstacle_left_person", "左侧有行人", "Person on the left", Case.NEAR),
        Control("event_obstacle_left_vehicle", "左侧有车辆", "Vehicle on the left", Case.BOTH),
        Control("event_obstacle_left", "左侧有障碍", "Obstacle on the left"),
        Control("event_obstacle_right_person", "右侧有行人", "Person on the right", Case.PLAIN),
        Control("event_obstacle_right_vehicle", "右侧有车辆", "Vehicle on the right", Case.NEAR),
        Control("event_obstacle_right", "右侧有障碍", "Obstacle on the right"),
        Control("event_obstacle_left_center_person", "左侧和前方有行人", "Person on the left and ahead", Case.BOTH),
        Control("event_obstacle_left_center_vehicle", "左侧和前方有车辆", "Vehicle on the left and ahead"),
        Control("event_obstacle_left_center", "左侧和前方有障碍", "Obstacles on the left and ahead"),
        Control("event_obstacle_center_right_person", "前方和右侧有行人", "Person ahead and on the right"),
        Control("event_obstacle_center_right_vehicle", "前方和右侧有车辆", "Vehicle ahead and on the right", Case.CRITICAL),
        Control("event_obstacle_center_right", "前方和右侧有障碍", "Obstacles ahead and on the right"),
        Control("event_obstacle_left_right_person", "左右两侧有行人", "People on both sides"),
        Control("event_obstacle_left_right_vehicle", "左右两侧有车辆", "Vehicles on both sides"),
        Control("event_obstacle_left_right", "左右两侧都有障碍", "Obstacles on both sides", Case.NEAR),
        Control("event_obstacle_multiple_person", "多个方向有行人", "People in multiple directions", Case.BOTH),
        Control("event_obstacle_multiple_vehicle", "多个方向有车辆", "Vehicles in multiple directions"),
        Control("event_obstacle_multiple", "多个方向有障碍", "Obstacles in multiple directions"),
    )

    fun sentences(locale: Locale, resolver: SceneEventTextResolver, quick: Boolean): List<TtsDurationProbe.Sentence> {
        val zh = locale.language == "zh"
        val prefix = if (zh) "注意，" else "Careful, "
        return buildList {
            for ((index, control) in controls.withIndex()) {
                val number = (if (zh) "中" else "英") + (index + 1).toString().padStart(2, '0')
                val key = control.key
                val base = if (zh) control.zh else control.en
                val plain = resolver.resolve(SceneEventText(key))
                // The full set needs both texts on each side. The quick set includes the change
                // from a plain control to a warning on a critical event that was not near.
                val cases = if (quick) control.quick else arrayOf(Case.PLAIN, Case.BOTH)
                for (case in cases) {
                    val priority = if (case.critical) EventPriority.CRITICAL else EventPriority.HIGH
                    val event = SceneEventText(key, isNear = case.near, priority = priority)
                    val current = if (event.isObstacleWarning) "C${number}警" else "C${number}常"
                    val original = when {
                        case.near -> "O${number}近"
                        base == plain -> "C${number}常"
                        else -> "O${number}原"
                    }
                    add(TtsDurationProbe.Sentence(key, current, resolver.resolve(event), event.minimumSpeechRate))
                    add(TtsDurationProbe.Sentence(key, original, if (case.near) prefix + base else base))
                }
            }
        }.distinctBy { it.text to it.minimumSpeechRate }
    }
}
