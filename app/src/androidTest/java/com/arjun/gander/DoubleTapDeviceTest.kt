package com.arjun.gander

import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.GeneralClickAction
import androidx.test.espresso.action.Press
import androidx.test.espresso.action.Tap
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A double tap zooms a document's pages to twice its fitted width, and the next
 * puts it back.
 *
 * In the WebView it has a half in the page, which turns Chromium's own off, and a half in the
 * app, which zooms the WebView. Only a device has both, and a WebView to zoom.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class DoubleTapDeviceTest {

    @get:Rule
    val retry = RetryRule()

    @Before
    fun setUp() {
        DeviceFixtures.clear()
    }

    @Test
    fun aWordPageZoomsInAboutThePlaceTappedAndBack() =
        zoomsInAboutThePlaceTappedAndBack("report.docx", STATUS_DONE)

    /**
     * A sheet's page zooms itself, so its column letters and frozen panes stay on screen, and says
     * how far: the WebView itself never zooms. What only a device shows is that a real double tap
     * reaches the page through the app's touch handling, and that the WebView does not zoom too.
     */
    @Test
    fun aSheetZoomsItselfInAboutThePlaceTappedAndBack() {
        openFixture("budget.xlsx").use { scenario ->
            WebViewProbe.await(scenario, STATUS_DONE, "budget.xlsx to be drawn")
            val opened = WebViewProbe.text(scenario, "String(vwSheetZoom())").toDouble()
            val before = sheetPlace(scenario)

            onView(isAssignableFrom(WebView::class.java)).perform(doubleTapOffCentre)
            WebViewProbe.await(
                scenario, "Math.abs(vwSheetZoom() / $opened - $DOUBLE_TAP_ZOOM) < 0.02", "the sheet to zoom in", 10_000
            )
            val after = sheetPlace(scenario)
            assertThat(after[0]).isWithin(4.0).of(before[0])
            assertThat(after[1]).isWithin(4.0).of(before[1])
            assertThat(WebViewProbe.eval(scenario, ZOOM)).isEqualTo("100")

            onView(isAssignableFrom(WebView::class.java)).perform(doubleTapOffCentre)
            WebViewProbe.await(scenario, "Math.abs(vwSheetZoom() - $opened) < 0.02", "the sheet to come back", 10_000)
        }
    }

    /** Where in the sheet, in its own px, the place a quarter across the screen and a third down it is */
    private fun sheetPlace(scenario: ActivityScenario<ViewerActivity>): List<Double> =
        WebViewProbe.text(scenario, "vwSheetPlace(innerWidth / 4, innerHeight / 3).join(' ')")
            .split(" ").map { it.toDouble() }

    private fun zoomsInAboutThePlaceTappedAndBack(fixture: String, drawn: String) {
        openFixture(fixture).use { scenario ->
            WebViewProbe.await(scenario, drawn, "$fixture to be drawn")
            assertThat(WebViewProbe.eval(scenario, ZOOM)).isEqualTo("100")
            val before = place(scenario)

            onView(isAssignableFrom(WebView::class.java)).perform(doubleTapOffCentre)
            val wanted = (DOUBLE_TAP_ZOOM * 100).toInt()
            WebViewProbe.await(scenario, "Math.abs($ZOOM - $wanted) <= 2", "$fixture to zoom in", 10_000)
            val after = place(scenario)
            assertThat(after[0]).isWithin(4).of(before[0])
            assertThat(after[1]).isWithin(4).of(before[1])

            onView(isAssignableFrom(WebView::class.java)).perform(doubleTapOffCentre)
            WebViewProbe.await(scenario, "$ZOOM === 100", "$fixture to come back", 10_000)
        }
    }

    private fun place(scenario: ActivityScenario<ViewerActivity>): List<Int> =
        WebViewProbe.text(scenario, UNDER_THE_FINGER).split(" ").map { it.toInt() }

    private val doubleTapOffCentre = GeneralClickAction(
        Tap.DOUBLE,
        { view ->
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            floatArrayOf(at[0] + view.width / 4f, at[1] + view.height / 3f)
        },
        Press.FINGER,
        InputDevice.SOURCE_TOUCHSCREEN,
        MotionEvent.BUTTON_PRIMARY,
    )

    private companion object {
        /** A Word or sheet page takes its status card down once it has drawn and fitted. */
        const val STATUS_DONE = "document.getElementById('vw-status').style.display === 'none'"

        /** How many hundredths of its fitted width the page is drawn at. */
        const val ZOOM = "Math.round(100 * document.documentElement.clientWidth / visualViewport.width)"

        /** Where in the document the place a quarter across the screen and a third down it is, in CSS px. */
        const val UNDER_THE_FINGER =
            "Math.round(visualViewport.pageLeft + visualViewport.width / 4) + ' ' +" +
                " Math.round(visualViewport.pageTop + visualViewport.height / 3)"
    }
}
