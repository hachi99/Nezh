package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The Debug-only screens' texts (src/debug/res) follow the project's rule (CLAUDE.md, Language and
 * localization): every translatable string exists in English and Spanish with the same format
 * arguments. `StringResourcesTest` covers src/main only.
 */
class DebugStringResourcesTest {

    private fun strings(dir: String): Map<String, List<String>> {
        val xml = File("src/debug/res/$dir/strings.xml").readText()
        return STRING.findAll(xml)
            .filter { "translatable=\"false\"" !in it.groupValues[2] }
            .associate { match -> match.groupValues[1] to ARGUMENT.findAll(match.groupValues[3]).map { it.value }.sorted().toList() }
    }

    @Test
    fun everyDebugStringHasItsSpanishWithTheSameArguments() {
        val english = strings("values")
        val spanish = strings("values-es")
        assertEquals("names", english.keys.sorted(), spanish.keys.sorted())
        english.forEach { (name, arguments) -> assertEquals(name, arguments, spanish[name]) }
    }

    private companion object {
        val STRING = Regex("""<string name="([^"]+)"([^>]*)>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val ARGUMENT = Regex("""%\d+\$[sd]""")
    }
}
