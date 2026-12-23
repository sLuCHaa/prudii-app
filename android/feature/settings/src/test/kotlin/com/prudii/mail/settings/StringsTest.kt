package com.prudii.mail.settings

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** The default language is English: no umlaut and no common German word in it. */
    @Test
    fun noGermanInEnglish() {
        val words = Regex("\\b(der|die|das|und|nicht|ist|ein|eine|keine|kein|wird|mit|für|oder|wenn|aber|noch|zum|zur|dein|deine|dir|du)\\b")
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml")).documentElement
        val nodes = (0 until root.childNodes.length).map(root.childNodes::item).filterIsInstance<Element>()
        for (node in nodes) {
            val text = node.textContent
            assertTrue("${node.getAttribute("name")}: $text", !text.any { it in "äöüßÄÖÜ" } && words.find(text) == null)
        }
    }

    /** Russian needs the forms one, few and many. */
    @Test
    fun russianPluralsHaveAllForms() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-ru/strings.xml")).documentElement
        val plurals = root.getElementsByTagName("plurals")
        for (i in 0 until plurals.length) {
            val node = plurals.item(i) as Element
            val items = node.getElementsByTagName("item")
            val quantities = (0 until items.length).map { (items.item(it) as Element).getAttribute("quantity") }.toSet()
            assertTrue("${node.getAttribute("name")} $quantities", quantities.containsAll(setOf("one", "few", "many")))
        }
    }
}
