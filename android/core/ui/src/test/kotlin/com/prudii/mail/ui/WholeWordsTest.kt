package com.prudii.mail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeWordsTest {
    @get:Rule
    val compose = createComposeRule()

    private var layout: TextLayoutResult? = null
    private var shown by mutableStateOf(Triple("", 100, 20f))
    private var started = false

    private fun show(text: String, width: Int, size: Float = 20f) {
        shown = Triple(text, width, size)
        if (!started) {
            started = true
            compose.setContent {
                val (text, width, size) = shown
                Box(Modifier.width(width.dp)) {
                    Text(text, autoSize = WholeWords(size.sp), onTextLayout = { layout = it })
                }
            }
        }
        compose.waitForIdle()
    }

    private val shownSize get() = layout!!.layoutInput.style.fontSize.value

    @Test
    fun breakableAddsAZeroWidthSpaceAfterDotAtAndColon() {
        assertEquals("imap.\u200Bexample.\u200Btest", "imap.example.test".breakable())
        assertEquals("anna@\u200Bexample.\u200Btest", "anna@example.test".breakable())
        assertEquals("host:\u200B993", "host:993".breakable())
    }

    @Test
    fun breakableLeavesASeparatorBeforeASpaceOrTheEndAlone() {
        assertEquals("Ende.", "Ende.".breakable())
        assertEquals("Ende. Neu", "Ende. Neu".breakable())
        assertEquals("a: b", "a: b".breakable())
        assertEquals("a@", "a@".breakable())
        assertEquals("tab.\tnext", "tab.\tnext".breakable())
        assertEquals("line.\nnext", "line.\nnext".breakable())
    }

    @Test
    fun breakableLeavesOtherTextUnchanged() {
        assertEquals("", "".breakable())
        assertEquals("Plain words only", "Plain words only".breakable())
        assertEquals("a-b_c/d", "a-b_c/d".breakable())
    }

    @Test
    fun breakableRunsOfSeparatorsGetASpaceAfterEachOneWithANonSpaceBehind() {
        assertEquals("a.\u200B.\u200Bb", "a..b".breakable())
    }

    @Test
    fun fullSizeWhenAllWordsFit() {
        show("Alle Wörter passen gut", width = 300)
        assertEquals(20f, shownSize, 0f)
        assertFalse(layout!!.breaksWords())
    }

    @Test
    fun manyLinesAtFullSizeAreFineWhenTheWordsStayWhole() {
        show("one two three four five six seven eight nine ten", width = 100)
        assertTrue(layout!!.lineCount > 1)
        assertEquals(20f, shownSize, 0f)
        assertFalse(layout!!.breaksWords())
    }

    @Test
    fun neverBelowHalfOfTheAskedSize() {
        show("Internationalization", width = 90)
        assertTrue("size: $shownSize", shownSize >= 10f)
    }

    @Test
    fun shrinksOnlyEnoughForTheLongestWord() {
        val word = "Internationalization"
        show("a $word", width = 140)
        val size = shownSize
        assertTrue("smaller than asked: $size", size < 20f)
        assertTrue("not below half: $size", size >= 10f)
        assertFalse(layout!!.breaksWords())
        // Asked for exactly that size, it stays: it is the largest size that holds the word.
        show("a $word", width = 140, size = size)
        assertEquals(size, shownSize, 0f)
    }

    @Test
    fun aWordThatEvenHalfTheSizeCannotHoldKeepsTheFullSizeAndBreaks() {
        show("Donaudampfschifffahrtsgesellschaft", width = 60)
        assertEquals(20f, shownSize, 0f)
        assertTrue(layout!!.breaksWords())
    }

    @Test
    fun aLongerWordGetsASmallerSizeThanAShorterOne() {
        show("Internationalization", width = 140)
        val short = shownSize
        show("Internationalizationally", width = 140)
        assertTrue(shownSize < short)
    }

    @Test
    fun sameSizeMeansEqualAutoSizes() {
        assertEquals(WholeWords(16.sp), WholeWords(16.sp))
        assertEquals(WholeWords(16.sp).hashCode(), WholeWords(16.sp).hashCode())
        assertFalse(WholeWords(16.sp) == WholeWords(18.sp))
    }
}
