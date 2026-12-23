package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import com.prudii.mail.rules.Recipient
import com.prudii.mail.rules.parseAddresses
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class RecipientFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val emitted = mutableListOf<String>()

    private fun show(initial: String = "", suggest: suspend (String) -> List<Recipient> = { emptyList() }) {
        compose.activityRule.scenario.onActivity {
            it.setContent {
                var value by remember { mutableStateOf(initial) }
                PrudiiTheme {
                    Column {
                        RecipientField(
                            label = "To", value = value,
                            onValueChange = { v ->
                                value = v
                                emitted += v
                            },
                            suggest = suggest, tag = "field-TO",
                        )
                        TextField("", {}, Modifier.testTag("other"))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun chips() = compose.onAllNodesWithTag("chip")

    private fun description(index: Int) =
        chips()[index].fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")

    @Test fun pasteList() {
        show()
        val list = (1..30).map { "person$it@example.test" } + listOf("person3@example.test", "PERSON7@example.test", "person30@example.test")
        compose.onNodeWithTag("field-TO").performTextInput(list.joinToString("\n"))
        chips().assertCountEquals(30)
        val saved = parseAddresses(emitted.last())
        assertEquals(30, saved.size)
        assertEquals(30, saved.map { it.address.lowercase() }.toSet().size)
    }

    @Test fun pasteListOfAColumnWithSpaces() {
        val entry = RecipientEntry("")
        entry.typed("a@example.test b@example.test  c@example.test ")
        assertEquals(listOf("a@example.test", "b@example.test", "c@example.test"), entry.chips.map { it.address })
        assertEquals("", entry.input)
    }

    @Test fun half() {
        show()
        compose.onNodeWithTag("field-TO").performTextInput("mara")
        chips().assertCountEquals(0)
        compose.onNodeWithTag("other").requestFocus()
        compose.waitForIdle()
        chips().assertCountEquals(1)
        val reason = compose.activity.getString(R.string.compose_recipient_reason_at)
        assertEquals(compose.activity.getString(R.string.compose_recipient_chip_invalid, "mara", reason), description(0))
        assertEquals("mara", emitted.last())
    }

    @Test fun halfTextSurvivesWithoutALeave() {
        show()
        compose.onNodeWithTag("field-TO").performTextInput("mara")
        assertEquals("mara", emitted.last())
    }

    @Test fun talkBack() {
        show("\"Mara Klein\" <mara@example.test>, mara")
        chips().assertCountEquals(2)
        assertEquals("Mara Klein, mara@example.test", description(0))
        val reason = compose.activity.getString(R.string.compose_recipient_reason_at)
        val invalid = description(1)
        assertEquals(compose.activity.getString(R.string.compose_recipient_chip_invalid, "mara", reason), invalid)
        assertTrue(invalid.contains("invalid"))
        val remove = compose.activity.getString(R.string.compose_recipient_remove)
        for (i in 0..1) {
            val actions = chips()[i].fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertEquals(listOf("Remove"), actions.map { it.label })
            assertEquals(remove, actions.single().label)
        }
        chips()[0].fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action()
        compose.waitForIdle()
        chips().assertCountEquals(1)
        assertEquals("mara", emitted.last())
    }

    @Test fun anAddressWithAFragmentOfAnUnquotedName() {
        val entry = RecipientEntry("")
        entry.typed("Klein, Mara <mara@example.test>")
        entry.commit()
        assertEquals(listOf("Klein", "mara@example.test"), entry.chips.map { it.address })
        assertEquals(InvalidReason.AT, invalidReason(entry.chips[0]))
        assertNull(invalidReason(entry.chips[1]))
    }

    @Test fun reasons() {
        assertEquals(InvalidReason.AT, invalidReason(Recipient("mara")))
        assertEquals(InvalidReason.FORM, invalidReason(Recipient("mara@example")))
        assertEquals(InvalidReason.FORM, invalidReason(Recipient("a b@example.test")))
        assertNull(invalidReason(Recipient("mara@example.test", "Mara")))
    }

    @Test fun separatorsMakeChips() {
        val entry = RecipientEntry("")
        entry.typed("a@example.test")
        assertEquals(0, entry.chips.size)
        entry.typed("a@example.test,")
        assertEquals(listOf("a@example.test"), entry.chips.map { it.address })
        assertEquals("", entry.input)
        entry.typed("b@example.test; c")
        assertEquals(listOf("a@example.test", "b@example.test"), entry.chips.map { it.address })
        assertEquals("c", entry.input)
        entry.typed("c@example.test ")
        assertEquals(3, entry.chips.size)
        entry.typed("mara ")
        assertEquals("mara ", entry.input)
        entry.typed("mara\n")
        assertEquals("mara", entry.chips.last().address)
        assertEquals(4, entry.chips.size)
        assertEquals("", entry.input)
    }

    @Test fun backspaceMarksThenRemoves() {
        val entry = RecipientEntry("a@example.test, b@example.test")
        assertEquals(false, RecipientEntry("").backspace())
        assertTrue(entry.backspace())
        assertEquals(1, entry.selected)
        assertEquals(2, entry.chips.size)
        assertTrue(entry.backspace())
        assertEquals(listOf("a@example.test"), entry.chips.map { it.address })
        assertNull(entry.selected)
        entry.typed("x")
        assertEquals(false, entry.backspace())
        assertEquals(1, entry.chips.size)
    }

    @Test fun backspaceKeyMarksThenRemoves() {
        show("a@example.test, b@example.test")
        compose.onNodeWithTag("field-TO").requestFocus()
        compose.onNodeWithTag("field-TO").performKeyInput { pressKey(Key.Backspace) }
        compose.waitForIdle()
        chips().assertCountEquals(2)
        assertEquals(compose.activity.getString(R.string.compose_recipient_selected), chips()[1].fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.onNodeWithTag("field-TO").performKeyInput { pressKey(Key.Backspace) }
        compose.waitForIdle()
        chips().assertCountEquals(1)
        assertEquals("a@example.test", emitted.last())
    }

    @Test fun noSpuriousEmitOnFocusChange() {
        show("\"Mara\" <mara@example.test>")
        compose.onNodeWithTag("field-TO").requestFocus()
        compose.onNodeWithTag("other").requestFocus()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), emitted)
    }

    @Test fun typingClearsTheMark() {
        val entry = RecipientEntry("a@example.test")
        entry.backspace()
        entry.typed("m")
        assertNull(entry.selected)
        assertEquals(1, entry.chips.size)
    }

    @Test fun tapMakesAChipEditable() {
        show("a@example.test")
        chips().assertCountEquals(1)
        chips()[0].performClick()
        compose.waitForIdle()
        chips().assertCountEquals(0)
        compose.onNodeWithTag("field-TO").assertTextContains("a@example.test")
    }

    @Test fun suggestionsMakeAChip() {
        val asked = mutableListOf<String>()
        show(suggest = { typed ->
            asked += typed
            listOf(Recipient("mara@example.test", "Mara Klein"), Recipient("marlen@example.test", "Marlen Böhm"))
        })
        compose.onNodeWithTag("field-TO").performTextInput("ma")
        compose.waitUntil(3000) { compose.onAllNodesWithTag("suggestion").fetchSemanticsNodes().size == 2 }
        assertEquals("ma", asked.last())
        compose.onAllNodesWithTag("suggestion")[0].performClick()
        compose.waitForIdle()
        chips().assertCountEquals(1)
        assertEquals("Mara Klein, mara@example.test", description(0))
        assertEquals("\"Mara Klein\" <mara@example.test>", emitted.last())
        compose.onAllNodesWithTag("suggestion").assertCountEquals(0)
    }

    @Test fun suggestionsLeaveOutChipsAlreadyThere() {
        show("mara@example.test", suggest = { listOf(Recipient("mara@example.test", "Mara Klein"), Recipient("marlen@example.test")) })
        compose.onNodeWithTag("field-TO").performTextInput("ma")
        compose.waitUntil(3000) { compose.onAllNodesWithTag("suggestion").fetchSemanticsNodes().size == 1 }
    }

    @Test fun highlightMarksTheStartOfEachNamePart() {
        assertEquals(listOf(0..1), highlightRanges("Mara Klein", listOf("ma"), onlyStart = false))
        assertEquals(listOf(4..5), highlightRanges("Kai Marten", listOf("ma"), onlyStart = false))
        assertEquals(listOf(0..1, 5..6), highlightRanges("Mara Klein", listOf("ma", "kl"), onlyStart = false))
        assertEquals(emptyList<IntRange>(), highlightRanges("Mara Klein", listOf("ara"), onlyStart = false))
        assertEquals(listOf(0..1), highlightRanges("mara@messebau.example", listOf("ma"), onlyStart = true))
        assertEquals(emptyList<IntRange>(), highlightRanges("kai@marten.example", listOf("ma"), onlyStart = true))
    }
}
