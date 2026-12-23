package com.prudii.mail.accounts

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class StringsTest {
    private val placeholder = Regex("%(\\d\\$)?[a-z]")

    /** Key to placeholders; every quantity of a plural must have the same ones. */
    private fun texts(folder: String): Map<String, Set<Set<String>>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml")).documentElement
        val nodes = (0 until root.childNodes.length).map(root.childNodes::item).filterIsInstance<Element>()
        return nodes.associate { node ->
            val items = node.getElementsByTagName("item")
            val values = if (node.tagName == "plurals") {
                (0 until items.length).map { items.item(it).textContent }
            } else {
                listOf(node.textContent)
            }
            "${node.tagName}:${node.getAttribute("name")}" to
                values.map { text -> placeholder.findAll(text).map { it.value }.toSet() }.toSet()
        }
    }

    @Test
    fun everyLanguageHasTheSameKeysAndPlaceholders() {
        val english = texts("values")
        for (language in listOf("de", "es", "fr", "pt", "ru", "zh")) {
            assertEquals(language, english, texts("values-$language"))
        }
    }
}
