package com.hachicorp.nezh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The English (default) and Spanish texts: every text exists in both, and each translation keeps
 * the same arguments (number, position and type), so no screen can show a missing text or crash
 * formatting one.
 */
class StringResourcesTest {

    private class Texts(file: String) {
        private val xml = File("src/main/res/$file/strings.xml").readText()
        val strings: Map<String, String> = Regex("""<string name="([^"]+)"([^>]*)>([^<]*)</string>""").findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[3] }
        val untranslatable: Set<String> = Regex("""<string name="([^"]+)" translatable="false"""").findAll(xml).map { it.groupValues[1] }.toSet()
        val plurals: Map<String, Map<String, String>> = Regex("""<plurals name="([^"]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .associate { p ->
                p.groupValues[1] to Regex("""<item quantity="(\w+)">([^<]*)</item>""").findAll(p.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
            }
    }

    private val english = Texts("values")
    private val spanish = Texts("values-es")

    /** The format arguments of [text], e.g. [%1$s, %2$d]; a text with none has none. */
    private fun arguments(text: String) = Regex("""%\d\$[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]""").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun everyTextIsInBothLanguages() {
        assertTrue("there are texts", english.strings.size > 100)
        assertEquals(english.strings.keys - english.untranslatable, spanish.strings.keys)
        assertEquals(english.plurals.keys, spanish.plurals.keys)
        assertTrue("untranslatable texts only in the default file", spanish.untranslatable.isEmpty())
    }

    @Test
    fun translationsKeepTheSameArguments() {
        spanish.strings.forEach { (name, text) ->
            assertEquals("arguments of $name", arguments(english.strings.getValue(name)), arguments(text))
        }
        spanish.plurals.forEach { (name, items) ->
            val englishItems = english.plurals.getValue(name)
            // Each language's own plural categories (CLDR): Spanish also has "many" (e.g. 1 000 000).
            assertEquals("quantities of $name", setOf("one", "many", "other"), items.keys)
            assertEquals("quantities of $name", setOf("one", "other"), englishItems.keys)
            // "one" may leave the number out ("A file…"); the others always have every argument.
            assertEquals("arguments of $name", arguments(englishItems.getValue("other")), arguments(items.getValue("other")))
            assertEquals("arguments of $name", arguments(englishItems.getValue("other")), arguments(items.getValue("many")))
        }
    }

    @Test
    fun noTextIsEmpty() {
        (english.strings + spanish.strings).forEach { (name, text) -> assertTrue("$name is empty", text.isNotBlank()) }
    }
}
