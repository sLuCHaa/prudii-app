package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private const val WARNING = "allen anderen Geräten: Handy, Tablet, PC und Webmail"
private const val SOONER = "Gilt auch für bereits abgerufene Mails"
private const val DAYS_ERROR = "Gib eine Zahl von 1 bis 365 ein."
private const val KEEP = "Auf dem Server lassen"
private const val AFTER_FETCH = "Nach dem Abruf vom Server löschen"
private const val WITH_LOCAL = "Endgültig gelöschte Mails auch auf dem Server löschen"

@RunWith(RobolectricTestRunner::class)
class Pop3RulePaneTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var rule by mutableStateOf(Pop3Rule())
    private var days by mutableStateOf("14")
    private var saved: Pop3Rule? = null

    private fun show(qualifiers: String = "de-w400dp-h800dp-port", fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val stored = saved
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    Pop3RulePane(
                        rule = rule,
                        onChange = { new -> rule = new },
                        saved = stored,
                        daysText = days,
                        onDaysText = { text ->
                            days = text
                            text.trim().toIntOrNull()?.takeIf { d -> d in 1..365 }?.let { d -> rule = rule.copy(days = d) }
                        },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())
    private fun switch() = compose.onNode(hasText(WITH_LOCAL) and isToggleable())
    private fun SemanticsNodeInteraction.tap(): SemanticsNodeInteraction {
        val scrolls = generateSequence(fetchSemanticsNode()) { it.parent }
            .any { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) }
        return (if (scrolls) performScrollTo() else this).performClick().also { compose.waitForIdle() }
    }
    private fun warning() = compose.onNode(hasText(WARNING, substring = true))
    private fun daysChip() = compose.onNode(hasText("vom Server löschen", substring = true) and !hasText("Abruf", substring = true) and hasClickAction())

    @Test
    fun offByDefault() {
        show()
        button(KEEP).assertIsSelected()
        switch().assertIsOff()
        warning().assertDoesNotExist()
    }

    @Test
    fun warningAppears() {
        show()
        warning().assertDoesNotExist()
        button(AFTER_FETCH).tap()
        warning().assertExists()
        assertEquals(Pop3Keep.AFTER_FETCH, rule.keep)
        button(KEEP).tap()
        warning().assertDoesNotExist()
        daysChip().tap()
        warning().assertExists()
        button(KEEP).tap()
        warning().assertDoesNotExist()
        switch().tap()
        warning().assertExists()

        val read = warning().fetchSemanticsNode().config
        assertEquals(LiveRegionMode.Polite, read[SemanticsProperties.LiveRegion])
        val spoken = read[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue(spoken, "einzige Kopie liegt dann auf diesem Gerät" in spoken)
        assertTrue(spoken, spoken.startsWith("Achtung"))
        switch().tap()
        warning().assertDoesNotExist()
    }

    @Test
    fun daysField() {
        show()
        daysChip().tap()
        for (bad in listOf("", "0", "366", "x")) {
            field("Tage nach dem Abruf").performTextReplacement(bad)
            text(DAYS_ERROR).assertExists()
        }
        for (good in listOf("1", "365")) {
            field("Tage nach dem Abruf").performTextReplacement(good)
            text(DAYS_ERROR).assertDoesNotExist()
        }
        assertEquals(Pop3Rule(Pop3Keep.AFTER_DAYS, 365, false), rule)
    }

    @Test
    fun soonerHint() {
        saved = Pop3Rule()
        show()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        button(AFTER_FETCH).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertExists()
        button(KEEP).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        // A rule that is no stricter than the stored one has no hint.
        saved = Pop3Rule(Pop3Keep.AFTER_FETCH)
        rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
        show()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        button(KEEP).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
    }

    @Test
    fun theWarningIsReadableOnEveryScreen() {
        for (size in listOf("de-w400dp-h800dp-port", "de-w700dp-h1000dp-port", "de-w1280dp-h800dp-land")) {
            for (scale in listOf(1f, 2f)) {
                rule = Pop3Rule(Pop3Keep.AFTER_FETCH)
                show(size, scale)
                val box = warning()
                box.assertIsDisplayed()
                val bounds = box.getUnclippedBoundsInRoot()
                val root = compose.onRoot().getUnclippedBoundsInRoot()
                assertTrue("$size $scale $bounds", bounds.left >= root.left && bounds.right <= root.right)
                val text = box.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
                for (part in listOf("Handy, Tablet, PC und Webmail", "einzige Kopie")) assertTrue("$size $scale", part in text)
            }
        }
    }
}
