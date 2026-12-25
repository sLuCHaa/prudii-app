package com.prudii.mail.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class SheetTest {
    @get:Rule val compose = createComposeRule()

    private var chosen by mutableStateOf("newest")
    private lateinit var input: InputModeManager
    private val options = listOf(Option("newest", "Newest first"), Option("oldest", "Oldest first"))

    private fun show() {
        compose.setContent {
            PrudiiTheme {
                input = LocalInputModeManager.current
                RowCard { PickRow("Order", options, chosen) { chosen = it } }
            }
        }
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) } // only then rows can have the focus
        compose.onNodeWithText("Order").assert(hasText("Newest first")).performClick()
        compose.waitForIdle()
    }

    private fun choice(text: String) = compose.onNode(
        hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun closed() {
        choice("Oldest first").assertDoesNotExist()
        compose.onNodeWithText("Order").assertIsFocused()
    }

    @Test
    fun the_sheet_closes_after_the_choice() {
        show()
        compose.onNode(hasText("Oldest first") and hasAnyAncestor(isDialog())).assertHeightIsAtLeast(48.dp)
        choice("Newest first").assertIsSelected()
        choice("Oldest first").performClick()
        assertEquals("oldest", chosen)
        compose.waitForIdle()
        closed()
        compose.onNodeWithText("Order").assert(hasText("Oldest first"))
    }

    @Test
    fun the_choice_is_seen_before_it_closes() {
        show()
        compose.mainClock.autoAdvance = false
        choice("Oldest first").performClick()
        compose.mainClock.advanceTimeBy(180)
        choice("Oldest first").assertIsSelected()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        closed()
    }

    @Test
    fun back_closes_the_sheet_without_a_choice() {
        show()
        @Suppress("DEPRECATION") compose.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
        closed()
        assertEquals("newest", chosen)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun with_room_it_is_a_menu() {
        show()
        compose.onNode(hasText("Oldest first") and hasAnyAncestor(isPopup())).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("oldest", chosen)
        compose.waitForIdle()
        closed()
    }
}
