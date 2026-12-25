package com.prudii.mail.inbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The marks of a row that only the eye sees; what is spoken stays one sentence. */
@Config(qualifiers = PHONE)
class MailRowItemTest : LayoutTest() {
    // Neither mark is told to TalkBack, so they are only in the unmerged tree.
    private fun dots() = compose.onAllNodesWithTag("account-dot", useUnmergedTree = true)
    private fun strokes() = compose.onAllNodesWithTag("unread", useUnmergedTree = true)

    @Test
    fun account_dot_lies_at_the_corner_of_the_picture() {
        seed { mail(twoAccounts().getValue("b"), "Kursplan") }
        show()
        dots().assertCountEquals(1)
        val row = mail("Kursplan").getUnclippedBoundsInRoot()
        val dot = dots()[0].getUnclippedBoundsInRoot()
        assertEquals(13.dp, dot.right - dot.left)
        // The density sets the height of the row, so from the top only the picture tells where the dot is: 2 outwards.
        val picture = compose.onNodeWithTag("row-picture", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(row.left + 16.dp, picture.left)
        assertEquals(44.dp, picture.right - picture.left)
        assertEquals(picture.right + 2.dp, dot.right)
        assertEquals(picture.bottom + 2.dp, dot.bottom)
    }

    @Test
    fun no_account_dot_with_one_account() {
        seed {
            account("a")
            mail(folder("a"), "Kursplan")
        }
        show()
        dots().assertCountEquals(0)
    }

    @Test
    fun no_account_dot_on_the_check_of_a_selected_mail() {
        seed {
            val inbox = twoAccounts().getValue("b")
            mail(inbox, "Kursplan")
            mail(inbox, "Raumplan")
        }
        show()
        hold("Kursplan")
        dots().assertCountEquals(1)
    }

    @Test
    fun only_unread_rows_have_the_stroke() {
        seed {
            val inbox = twoAccounts().getValue("b")
            mail(inbox, "Kursplan")
            mail(inbox, "Raumplan", read = true)
        }
        show()
        strokes().assertCountEquals(1)
        val row = mail("Kursplan").getUnclippedBoundsInRoot()
        val stroke = strokes()[0].getUnclippedBoundsInRoot()
        assertEquals(row.left + 3.dp, stroke.left)
        assertEquals(3.dp, stroke.right - stroke.left)
        assertEquals(row.top + 18.dp, stroke.top)
        assertEquals(row.bottom - 18.dp, stroke.bottom)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun a_loading_row_is_as_high_as_a_real_one() {
        seed { mail(twoAccounts().getValue("b"), "Kursplan", text = "Anbei der Plan") }
        show()
        // The row keeps 1 dp above and below its ground.
        val real = mail("Kursplan").getUnclippedBoundsInRoot().run { bottom - top } + 2.dp
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { Box(Modifier.testTag("loading")) { SkeletonRow() } } }
        }
        compose.waitForIdle()
        val loading = compose.onNodeWithTag("loading").getUnclippedBoundsInRoot().run { bottom - top }
        assertEquals(real.value, loading.value, 1f)
    }

    @Test
    fun the_row_is_inset_and_still_one_sentence() {
        seed { mail(twoAccounts().getValue("b"), "Kursplan") }
        show()
        val row = mail("Kursplan")
        assertEquals(8.dp, row.getUnclippedBoundsInRoot().left)
        assertEquals(392.dp, row.getUnclippedBoundsInRoot().right)
        val spoken = row.fetchSemanticsNode().config
        assertEquals(null, spoken.getOrNull(SemanticsProperties.Text))
        assertEquals(1, spoken[SemanticsProperties.ContentDescription].size)
    }
}
