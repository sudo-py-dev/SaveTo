// Checks that every translated string catalog matches the English one.
package com.save.to

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class StringCatalogTest {

    private val resDir = File("src/main/res")

    /** Maps each string or plural item key to the placeholders it uses. */
    private fun catalog(dir: File): Map<String, List<String>> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val root = factory.newDocumentBuilder().parse(File(dir, "strings.xml")).documentElement
        val entries = mutableMapOf<String, List<String>>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            val name = node.getAttribute("name")
            when (node.tagName) {
                "string" -> entries[name] = placeholders(node.textContent)
                "plurals" -> {
                    // Item counts differ by language; the "other" form must exist everywhere.
                    val items = node.getElementsByTagName("item")
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        if (item.getAttribute("quantity") == "other") {
                            entries["$name#other"] = placeholders(item.textContent)
                        }
                    }
                }
            }
        }
        return entries
    }

    private fun placeholders(text: String) =
        Regex("%\\d+\\$[a-z]").findAll(text).map { it.value }.sorted().toList()

    private fun translations() = resDir.listFiles { f ->
        f.isDirectory && f.name.startsWith("values-") && File(f, "strings.xml").exists()
    }.orEmpty().sortedBy { it.name }

    @Test
    fun everyTranslationHasTheEnglishKeysAndPlaceholders() {
        val english = catalog(File(resDir, "values"))
        assertTrue("English catalog not found", english.isNotEmpty())
        val translations = translations()
        assertTrue("No translations found", translations.isNotEmpty())
        for (dir in translations) {
            assertEquals("${dir.name}: placeholders or keys differ from English", english, catalog(dir))
        }
    }

    @Test
    fun noInvisibleOrBidiControlCharacters() {
        val hidden = Regex("[​-‏‪-‮⁦-⁩﻿]")
        for (dir in translations() + File(resDir, "values")) {
            File(dir, "strings.xml").readLines().forEachIndexed { index, line ->
                assertTrue("${dir.name}/strings.xml:${index + 1} has a hidden control character",
                    !hidden.containsMatchIn(line))
            }
        }
    }
}
