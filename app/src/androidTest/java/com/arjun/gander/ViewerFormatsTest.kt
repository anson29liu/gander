package com.arjun.gander

import androidx.test.espresso.web.assertion.WebViewAssertions.webMatches
import androidx.test.espresso.web.sugar.Web.onWebView
import androidx.test.espresso.web.webdriver.DriverAtoms.findElement
import androidx.test.espresso.web.webdriver.DriverAtoms.getText
import androidx.test.espresso.web.webdriver.Locator
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.hamcrest.Matchers.containsString
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One document of every Office format, opened end to end on a device.
 *
 * Deliberately shallow: each of these renders a real file with the real
 * library inside the real WebView, and asserts that something recognisable
 * from the document came out. What each renderer does in detail is covered
 * far more cheaply in tests/viewer.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ViewerFormatsTest {

    @get:Rule
    val retry = RetryRule()

    @Before
    fun setUp() {
        DeviceFixtures.clear()
    }

    private fun expect(fixture: String, selector: String, text: String) {
        openFixture(fixture).use {
            onWebView()
                .withElement(findElement(Locator.CSS_SELECTOR, selector))
                .check(webMatches(getText(), containsString(text)))
        }
    }

    @Test
    fun aWordDocumentRenders() =
        expect("report.docx", "#container", "Field Survey")

    @Test
    fun aSpreadsheetRenders() =
        expect("budget.xlsx", "#sheet", "Surveying")

    @Test
    fun aSlideDeckRenders() =
        expect("deck.pptx", "#result", "Willowmere")

    /** A format this fork does not open gets the card, with no way into a text viewer. */
    @Test
    fun anUnsupportedFormatGetsTheCard() {
        openFixture("opaque.xyz").use {
            onWebView()
                .withElement(findElement(Locator.CSS_SELECTOR, "body"))
                .check(webMatches(getText(), containsString("Word, Excel and PowerPoint")))
        }
    }

    // The legacy formats read by Gander's own code rather than a library, on the
    // one page that asks the file's bytes which it is

    @Test
    fun aWord97DocumentRenders() =
        expect("legacy.doc", "#container", "Field Survey")

    // Word's single-file XML under a .doc name, which the app sends to docx.html instead
    @Test
    fun aWordXmlPackageDocRenders() =
        expect("word-package.doc", "#container", "Willowmere package marker")

    @Test
    fun anOlderPowerPointRendersAsAnOutline() =
        expect("outline.ppt", "#container", "Field Survey")
}
