package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class StoragePageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun measuringShowsDotsAndTheWord() {
        rule.setContent { PrudiiTheme { StoragePage(null, {}, {}) } }
        rule.onNodeWithText("Measuring …").assertIsDisplayed()
        rule.onNodeWithText("Remove loaded attachments").assertIsNotEnabled()
    }

    @Test
    fun everythingZeroDrawsAnEmptyBarAndTheButtonIsOff() {
        rule.setContent { PrudiiTheme { StoragePage(StorageUse(0, 0, 0), {}, {}) } }
        rule.onNodeWithText("on this device").assertIsDisplayed()
        rule.onNodeWithText("Loaded attachments").assertIsDisplayed()
        rule.onNodeWithText("Remove loaded attachments").assertIsNotEnabled()
    }

    @Test
    fun importRowOnlyWithAWayToTakeOver() {
        var opened = 0
        rule.setContent { PrudiiTheme { StoragePage(StorageUse(1, 2, 3), {}, {}, onOpenImport = { opened++ }) } }
        rule.onNodeWithText("Take over from PC").performScrollTo().performClick()
        assertEquals(1, opened)
        rule.onNodeWithText("Remove loaded attachments").assertIsEnabled()
    }

    @Test
    fun noImportRowWithoutIt() {
        rule.setContent { PrudiiTheme { StoragePage(StorageUse(1, 2, 3), {}, {}) } }
        rule.onAllNodesWithText("Take over from PC").assertCountEquals(0)
    }

}
