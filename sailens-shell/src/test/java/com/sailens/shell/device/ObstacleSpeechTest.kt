package com.sailens.shell.device

import com.sailens.guidance.model.common.DirectionBias
import com.sailens.guidance.model.common.DistanceLevel
import com.sailens.guidance.model.common.EventCategory
import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.guidance.model.scene.SceneEventMessageKeys
import com.sailens.guidance.processor.decision.SpeechScale
import com.sailens.shell.R
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Locale

/** Bind the JVM's resource IDs to the two real translations, including localized string aliases. */
internal fun eventResolver(locale: Locale): SceneEventTextResolver {
    val values = if (locale.language == "zh") "values-zh" else "values"
    val xml = File("src/main/res/$values/strings.xml").readText()
    val words = Regex("""<string name="(event_\w+)"[^>]*>(.*?)</string>""").findAll(xml)
        .associate { it.groupValues[1] to it.groupValues[2] }
    val names = R.string::class.java.fields.filter { it.name.startsWith("event_") }.associate { it.getInt(null) to it.name }
    return SceneEventTextResolver { id, args ->
        val text = words.getValue(names.getValue(id))
        val format = if (text.startsWith("@string/")) words.getValue(text.removePrefix("@string/")) else text
        if (args.isEmpty()) format else String.format(locale, format, *args)
    }
}

class ObstacleSpeechTest {
    @Test
    fun `all obstacle keys use the exact localized sentence with one warning for critical or near`() {
        val lines = File("src/test/resources/obstacle-speech.tsv").readLines().drop(1).map { it.split('\t') }
        val keys = SceneEventMessageKeys.all.filter { it.startsWith("event_obstacle_") }
        assertEquals(keys.sorted(), lines.map { it.first() }.sorted())
        for ((index, locale) in listOf(Locale.SIMPLIFIED_CHINESE, Locale.US).withIndex()) {
            val resolver = eventResolver(locale)
            val announcements = GuidanceAnnouncements(resolver)
            for (row in lines) {
                for (priority in EventPriority.entries) for (distance in DistanceLevel.entries + null) {
                    val event = SceneEvent(
                        timestamp = 100,
                        category = EventCategory.OBSTACLE,
                        priority = priority,
                        messageKey = row.first(),
                        messageParams = mapOf("count" to "3", "zones" to "left,right"),
                        expiresAt = 3100,
                        dedupeKey = "obstacle",
                        distance = distance,
                    )
                    val warning = priority == EventPriority.CRITICAL || distance == DistanceLevel.NEAR
                    val expected = row[index + if (warning) 3 else 1]
                    val announcement = announcements.announcementFor(event)
                    val scenario = "${row.first()} / $priority / $distance / $locale"
                    assertEquals(scenario, expected, resolver.resolve(event.toSceneEventText()))
                    assertEquals(scenario, expected, announcement.text)
                    assertEquals(scenario, if (warning) 1.65f else null, announcement.minimumSpeechRate)
                    assertEquals(event.messageKey, announcement.key)
                    assertEquals(event.expiresAt, announcement.expiresAtMs)
                    assertEquals(SpeechScale.of(event), announcement.priority)
                }
            }
        }
    }

    @Test
    fun `non obstacle alerts and unknown keys cannot inherit an obstacle warning`() {
        for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.US)) {
            val resolver = eventResolver(locale)
            for (key in SceneEventMessageKeys.all.filterNot { it.startsWith("event_obstacle_") } + "event_obstacle_unknown") {
                val plain = SceneEventText(key)
                val urgent = plain.copy(priority = EventPriority.CRITICAL, isNear = true)
                assertEquals(resolver.resolve(plain), resolver.resolve(urgent))
                assertEquals(null, urgent.minimumSpeechRate)
            }
        }
    }

    @Test
    fun `a supplied direction hint survives and neither side is inferred from the obstacle`() {
        val input = SceneEventText("event_obstacle_center_person", isNear = true, directionHint = DirectionBias.LEFT)
        assertEquals("前方有人，靠左", eventResolver(Locale.SIMPLIFIED_CHINESE).resolve(input))
        assertEquals("Person ahead, keep right", eventResolver(Locale.US).resolve(input.copy(directionHint = DirectionBias.RIGHT)))
    }
}
