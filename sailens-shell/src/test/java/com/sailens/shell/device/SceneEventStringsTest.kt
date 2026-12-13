package com.sailens.shell.device

import com.sailens.guidance.model.scene.SceneEventMessageKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneEventStringsTest {

    @Test
    fun `every key Guidance can emit has a string resource, and nothing else is mapped`() {
        assertEquals(
            "Keys Guidance emits without a string (they would be read aloud raw), or strings " +
                "mapped to keys Guidance never emits",
            SceneEventMessageKeys.all.sorted(),
            SceneEventStrings.byKey.keys.sorted(),
        )
    }

    @Test
    fun `every mapped resource is a distinct real id`() {
        val ids = SceneEventStrings.byKey.values
        assertTrue(ids.all { it != 0 })
        assertEquals(ids.size, ids.toSet().size)
    }

    /**
     * The ground-contact comparison relies on event metadata such as the count not being spoken.
     * Only the direction wrappers take the resolved phrase as a parameter.
     */
    @Test
    fun `no event message takes a parameter`() {
        for (values in listOf("values", "values-zh")) {
            val xml = java.io.File("src/main/res/$values/strings.xml").readText()
            val bodies = Regex("""<string name="(event_warning_\w+)"""").findAll(xml).map { it.groupValues[1] }
            for (key in SceneEventMessageKeys.all + bodies) {
                val text = Regex("""<string name="${Regex.escape(key)}"[^>]*>(.*?)</string>""").find(xml)?.groupValues?.get(1)
                assertTrue("$values: no string named $key", text != null)
                assertTrue("$values/$key takes a parameter: $text", !Regex("""%(\d+\$)?[sd]""").containsMatchIn(text!!))
            }
        }
    }
}
