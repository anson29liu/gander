package com.arjun.gander

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Reading the engine version, and deciding what each viewer page is told about it.
 *
 * Every case here is a device that actually behaves this way; the reasoning
 * is in the KDoc beside each constant in WebViewFloor.kt.
 */
class WebViewFloorTest {

    private companion object {
        /** A current Android System WebView on a Pixel. */
        const val UA_MODERN =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, " +
                "like Gecko) Version/4.0 Chrome/138.0.7204.179 Mobile Safari/537.36"

        /** An old engine, but plainly a Chromium one. */
        const val UA_OLD =
            "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Version/4.0 Chrome/110.0.5481.65 Mobile Safari/537.36"

        /** A vendor engine whose user agent carries no Chrome/ token at all. */
        const val UA_NO_TOKEN =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Version/4.0 Mobile Safari/537.36"
    }

    // ---------------------------------------------------------------
    // chromiumMajor
    // ---------------------------------------------------------------

    /**
     * The whole reason the user agent comes first. Huawei numbers its WebView
     * package 15.0.4.326, which parses to 15 and would be dismissed as
     * unreadable, while the engine inside it says what it really is.
     */
    @Test
    fun theUserAgentWinsOverAVendorPackageNumber() {
        assertThat(chromiumMajor(UA_MODERN) { "15.0.4.326" }).isEqualTo(138)
        assertThat(chromiumMajor(UA_OLD) { "15.0.4.326" }).isEqualTo(110)
    }

    /** The package is the fallback when the user agent names no engine. */
    @Test
    fun thePackageVersionAnswersWhenTheUserAgentDoesNot() {
        assertThat(chromiumMajor(UA_NO_TOKEN) { "138.0.7204.179" }).isEqualTo(138)
        assertThat(chromiumMajor(null) { "125.0.6422.165" }).isEqualTo(125)
    }

    /**
     * The package is only asked once the user agent has failed to answer. That
     * lookup can throw on a provider in a bad state, and a throw must not cost a
     * version the user agent already gave.
     */
    @Test
    fun thePackageIsNotAskedOnceTheUserAgentHasAnswered() {
        var asked = false
        assertThat(chromiumMajor(UA_OLD) { asked = true; "124.0.6367.0" }).isEqualTo(110)
        assertThat(asked).isFalse()
    }

    /**
     * A number below the floor is a vendor scheme, not an engine that predates
     * updatable WebView. Treated as unreadable so the caller can decide, which
     * for an unlocked provider means letting the document through.
     */
    @Test
    fun aNumberTooLowToBeChromiumIsNotAVersion() {
        assertThat(chromiumMajor(null) { "15.0.4.326" }).isNull()
        assertThat(chromiumMajor(null) { "1.0" }).isNull()
        assertThat(chromiumMajor("Mozilla/5.0 Chrome/15.0.874.106") { null }).isNull()
        // and exactly at the floor it is
        assertThat(chromiumMajor(null) { "30.0.0.0" }).isEqualTo(30)
    }

    @Test
    fun nothingReadableGivesNull() {
        assertThat(chromiumMajor(null) { null }).isNull()
        assertThat(chromiumMajor(UA_NO_TOKEN) { null }).isNull()
        assertThat(chromiumMajor("") { "" }).isNull()
        assertThat(chromiumMajor(UA_NO_TOKEN) { "not-a-version" }).isNull()
    }

    // ---------------------------------------------------------------
    // webViewFloorParams
    // ---------------------------------------------------------------

    /**
     * Only Word is drawn by a library with a floor. Every other Office page's
     * scripts parse as ES2015, so none of them is ever blocked.
     */
    @Test
    fun noFormatWithoutAFloorIsEverBlocked() {
        val floorless = FileKind.entries.filter { minChromiumMajor(it) == null }
        assertThat(floorless).doesNotContain(FileKind.DOCX)
        assertThat(floorless).containsExactlyElementsIn(
            listOf(FileKind.PROSE, FileKind.XLSX, FileKind.PPTX, FileKind.UNSUPPORTED)
        )
        floorless.forEach { kind ->
            assertThat(webViewFloorParams(kind, 60, locked = true)).isEmpty()
            assertThat(webViewFloorParams(kind, null, locked = true)).isEmpty()
        }
    }

    @Test
    fun anEngineAtOrAboveTheFloorAddsNothing() {
        assertThat(webViewFloorParams(FileKind.DOCX, DOCX_PREVIEW_MIN_CHROMIUM_MAJOR, false))
            .isEmpty()
        assertThat(webViewFloorParams(FileKind.DOCX, 138, false)).isEmpty()
    }

    @Test
    fun anOldEngineIsNamedAlongsideTheFloorItMisses() {
        assertThat(webViewFloorParams(FileKind.DOCX, 64, locked = false))
            .isEqualTo("&webview=64&needs=80")
        assertThat(webViewFloorParams(FileKind.DOCX, 79, locked = false))
            .isEqualTo("&webview=79&needs=80")
    }

    /** On a locked provider the page drops the advice to go and update. */
    @Test
    fun aLockedProviderIsFlagged() {
        assertThat(webViewFloorParams(FileKind.DOCX, 64, locked = true))
            .isEqualTo("&webview=64&needs=80&locked=1")
    }

    /**
     * An unreadable version is waved through, locked or not: nothing says a
     * provider that reports no version is below 80, and refusing Word files on
     * a WebView that works is the worse mistake.
     */
    @Test
    fun anUnreadableVersionIsWavedThrough() {
        FileKind.entries.forEach { kind ->
            assertThat(webViewFloorParams(kind, null, locked = false)).isEmpty()
            assertThat(webViewFloorParams(kind, null, locked = true)).isEmpty()
        }
    }

    // ---------------------------------------------------------------

    @Test
    fun huaweiIsTheOneLockedProvider() {
        assertThat(LOCKED_WEBVIEW_PACKAGES).containsExactly("com.huawei.webview")
    }

    // ---------------------------------------------------------------
    // Which pages search their own text, through find.js
    // ---------------------------------------------------------------

    /**
     * The Office pages do, from the engine that can mark what it found; below it
     * they keep Chromium's own find. The unsupported card has nothing to search.
     */
    @Test
    fun pagesSearchThemselvesWhereTheEngineCanMarkWhatItFound() {
        val finders = listOf(FileKind.DOCX, FileKind.PROSE, FileKind.XLSX, FileKind.PPTX)
        for (kind in finders) {
            assertThat(searchesInPage(kind, HIGHLIGHT_MIN_CHROMIUM_MAJOR)).isTrue()
            assertThat(searchesInPage(kind, HIGHLIGHT_MIN_CHROMIUM_MAJOR - 1)).isFalse()
            // A version that could not be read is taken as new enough, as the floors take it
            assertThat(searchesInPage(kind, null)).isTrue()
        }
        assertThat(searchesInPage(FileKind.UNSUPPORTED, 150)).isFalse()
    }

    @Test
    fun theHighlightApiArrivedInChromium105() {
        assertThat(HIGHLIGHT_MIN_CHROMIUM_MAJOR).isEqualTo(105)
    }
}
