package com.opensource.i2pradio.ui.browse

import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.library.TextAction
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlacesTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val many = ('A'..'Z').flatMap { a -> listOf(Country("${a}1", "$a one", 5), Country("${a}2", "$a two", null)) }
    private var countries by mutableStateOf(many)
    private val list = LazyListState()

    private fun show() = StateRestorationTester(rule).apply {
        setContent { RadioTheme(Look()) { PlacesPage(countries, null, emptySet(), list, {}, {}, {}) } }
    }

    /** Over Tor the directory answers long after the page was opened. */
    @Test
    fun otherCountriesCanComeWhileTheFingerIsOnTheLetters() {
        show()
        rule.onNodeWithTag("letters").performTouchInput { down(Offset(width / 2f, height - 5f)) }
        rule.waitForIdle()
        assertTrue("Z", list.firstVisibleItemIndex > 30)
        rule.runOnIdle { countries = many.take(4) }
        rule.waitForIdle()
        rule.onNodeWithTag("letters").performTouchInput { moveBy(Offset(0f, -20f)); up() }
        // The list decides the letter again.
        rule.runOnIdle { countries = many }
        rule.onNodeWithTag("places").performScrollToIndex(0)
        rule.waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)
    }

    /** Android 7.0 cannot group digits in the language of no country. */
    @Test
    fun aCountryWithThousandsOfStationsIsShown() {
        countries = listOf(Country("US", "United States", 52100))
        show()
        rule.onNodeWithContentDescription("United States, 52100 stations", substring = true).assertExists()
    }

    @Test
    fun onlyAnotherSearchGoesBackToTheTop() {
        val again = show()
        rule.onNodeWithTag("places").performScrollToIndex(20)
        rule.runOnIdle { assertEquals(20, list.firstVisibleItemIndex) }
        // The phone is turned.
        again.emulateSavedInstanceStateRestore()
        rule.runOnIdle { assertEquals(20, list.firstVisibleItemIndex) }
        rule.onNode(hasSetTextAction()).performTextInput("o")
        rule.runOnIdle { assertEquals(0, list.firstVisibleItemIndex) }
        rule.onNodeWithTag("places").performScrollToIndex(20)
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.runOnIdle { assertEquals(0, list.firstVisibleItemIndex) }
    }

    private fun resources(language: String): Resources =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale(language)) }).resources

    /** The title is never squeezed by the button beside it. */
    @Test
    fun theHeaderHasRoomForLongWordsInLargeText() {
        var language by mutableStateOf("en")
        var font by mutableStateOf(1f)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                RadioTheme(Look()) {
                    Box(Modifier.width(360.dp)) {
                        PageHeader(resources(language).getString(R.string.find_places), {}) { TextAction(resources(language).getString(R.string.find_edit_pinned), {}) }
                    }
                }
            }
        }
        for (scale in listOf(1f, 2f)) for (tongue in listOf("en", "fr", "ru", "tr", "de", "uk", "es", "pt")) {
            rule.runOnIdle { language = tongue; font = scale }
            val texts = listOf(R.string.find_places, R.string.find_edit_pinned).map { resources(tongue).getString(it) }
            for (text in texts) {
                val node = rule.onNodeWithText(text)
                val layouts = mutableListOf<TextLayoutResult>()
                rule.runOnUiThread { rule.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
                val lines = layouts.single()
                // Lines end only between words.
                for (line in 0 until lines.lineCount - 1) assertTrue("$tongue $scale $text", text[lines.getLineEnd(line) - 1] == ' ')
                assertTrue("$tongue $scale $text", !lines.hasVisualOverflow && node.getUnclippedBoundsInRoot().run { left >= 0.dp && right <= 360.dp && width > 0.dp })
            }
        }
    }
}
