package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** «Nezh Cast» texts (Debug resources): each in English and Spanish, with the same arguments. */
class CastStringsTest {

    private fun texts(folder: String): Map<String, String> {
        val xml = File("src/debug/res/$folder/strings.xml").readText()
        return Regex("""<string name="(nezhcast_[^"]+)"([^>]*)>([^<]*)</string>""").findAll(xml)
            .filterNot { it.groupValues[2].contains("translatable=\"false\"") }
            .associate { it.groupValues[1] to it.groupValues[3] }
    }

    private fun arguments(text: String) = Regex("""%\d\$[a-zA-Z]""").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun everyCastTextIsInBothLanguagesWithTheSameArguments() {
        val english = texts("values")
        val spanish = texts("values-es")
        assertTrue("the button's texts are there", english.keys.containsAll(listOf("nezhcast_button", "nezhcast_button_stopping", "nezhcast_close")))
        assertEquals(english.keys, spanish.keys)
        english.forEach { (name, text) -> assertEquals("arguments of $name", arguments(text), arguments(spanish.getValue(name))) }
        assertTrue("no empty text", (english.values + spanish.values).none { it.isBlank() })
    }
}
