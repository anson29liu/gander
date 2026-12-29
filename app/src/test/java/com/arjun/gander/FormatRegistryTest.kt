package com.arjun.gander

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The format list exists in four places, and they drift.
 *
 * [FileKind] routes a file once it is open. The manifest's two intent filters
 * decide whether Gander Office is offered in the share sheet at all. The welcome grid
 * names the kinds, and a string in strings.xml describes that grid to a screen
 * reader. Adding a format touches all four, and forgetting one is silent: the
 * app either never appears in the chooser, or appears and then says it cannot
 * open the thing it just claimed.
 *
 * This is the test that fails until they agree.
 */
@RunWith(AndroidJUnit4::class)
class FormatRegistryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packageManager: PackageManager = context.packageManager

    private companion object {
        val MANIFEST = File("src/main/AndroidManifest.xml").readText()

        /** Every mimeType the manifest claims, in declaration order with duplicates. */
        fun claimedMimes(): List<String> =
            Regex("""android:mimeType="([^"]+)"""").findAll(MANIFEST)
                .map { it.groupValues[1] }
                .toList()

        /** The mimeTypes inside one intent-filter naming [action]. */
        fun mimesFor(action: String): Set<String> {
            val filters = Regex("""<intent-filter>(.*?)</intent-filter>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(MANIFEST)
                .map { it.groupValues[1] }
            val filter = filters.first { it.contains("android.intent.action.$action") }
            return Regex("""android:mimeType="([^"]+)"""").findAll(filter)
                .map { it.groupValues[1] }
                .toSet()
        }
    }

    private fun resolves(action: String, mime: String): Boolean {
        val intent = Intent(action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            if (action == Intent.ACTION_VIEW) {
                setDataAndType(Uri.parse("content://test.fixtures/a"), mime)
            } else {
                type = mime
            }
        }
        return packageManager.queryIntentActivities(intent, 0).any {
            it.activityInfo.name == ViewerActivity::class.java.name
        }
    }

    // ---------------------------------------------------------------
    // The manifest against itself
    // ---------------------------------------------------------------

    /**
     * VIEW is "Open with"; SEND is the share sheet. A format offered by one
     * and not the other works from the file manager and is invisible from
     * Gmail, or the reverse, and nothing says so.
     */
    @Test
    fun bothIntentFiltersClaimTheSameFormats() {
        assertThat(mimesFor("VIEW")).isEqualTo(mimesFor("SEND"))
    }

    @Test
    fun noMimeTypeIsClaimedTwiceInTheSameFilter() {
        val all = claimedMimes()
        assertThat(all).hasSize(mimesFor("VIEW").size + mimesFor("SEND").size)
    }

    @Test
    fun theViewerIsTheActivityThatAnswers() {
        mimesFor("VIEW").forEach { mime ->
            assertThat("$mime resolves to the viewer: ${resolves(Intent.ACTION_VIEW, mime)}")
                .isEqualTo("$mime resolves to the viewer: true")
        }
    }

    @Test
    fun theShareSheetOffersTheViewerForEveryClaimedFormat() {
        mimesFor("SEND").forEach { mime ->
            assertThat("$mime resolves to the viewer: ${resolves(Intent.ACTION_SEND, mime)}")
                .isEqualTo("$mime resolves to the viewer: true")
        }
    }

    // ---------------------------------------------------------------
    // The manifest against FileKind
    // ---------------------------------------------------------------

    /**
     * A share with no filename, which is what a mail client or a chat app
     * routinely sends, arrives with a MIME type and nothing else. If the
     * manifest claims a type that [FileKind.detect] cannot place, Gander Office
     * offers itself in the chooser and then shows the unsupported card. There
     * are no wildcards and no generic-binary claim: Office only, exactly.
     */
    @Test
    fun everyFormatTheManifestClaimsCanBeRoutedByMimeAlone() {
        val claimed = mimesFor("VIEW")
        assertThat(claimed.none { it.endsWith("/*") }).isTrue()
        claimed.forEach { mime ->
            assertThat("$mime routes to: ${FileKind.detect("", mime)}")
                .isNotEqualTo("$mime routes to: ${FileKind.UNSUPPORTED}")
        }
    }

    /** Nothing but the six Office types is claimed, in either filter. */
    @Test
    fun onlyTheSixOfficeTypesAreClaimed() {
        assertThat(mimesFor("VIEW")).containsExactly(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/msword",
            "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint",
        )
    }

    /**
     * And the other way: a format Gander Office can render but does not claim never
     * gets offered, so the reader has to go and find the file themselves.
     */
    @Test
    fun everyFormatWithARendererIsClaimedByTheManifest() {
        val claimed = mimesFor("VIEW")
        val shouldBeOffered = mapOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                to FileKind.DOCX,
            "application/msword" to FileKind.PROSE,
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                to FileKind.XLSX,
            "application/vnd.ms-excel" to FileKind.XLSX,
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                to FileKind.PPTX,
            "application/vnd.ms-powerpoint" to FileKind.PROSE,
        )
        shouldBeOffered.forEach { (mime, kind) ->
            assertThat("$mime claimed: ${mime in claimed}").isEqualTo("$mime claimed: true")
            assertThat(FileKind.detect("", mime)).isEqualTo(kind)
        }
    }

    // ---------------------------------------------------------------
    // The sentence that says what Gander opens
    // ---------------------------------------------------------------

    /**
     * The first screen reads this sentence out in place of its three tiles, so it has
     * to name every kind. The when has no else, so a new kind doesn't compile until
     * it says which words name it.
     */
    @Test
    fun theSentenceSayingWhatGanderOpensNamesEveryKind() {
        val sentence = context.getString(R.string.what_it_opens).lowercase()
        FileKind.values().forEach { kind ->
            // One list for each thing the kind covers; any word in it names that thing.
            val names: List<List<String>> = when (kind) {
                FileKind.DOCX -> listOf(listOf("word"))
                FileKind.PROSE -> listOf(listOf("word"), listOf("powerpoint"))
                FileKind.XLSX -> listOf(listOf("excel", "spreadsheet"))
                FileKind.PPTX -> listOf(listOf("powerpoint", "slide", "presentation"))
                FileKind.UNSUPPORTED -> emptyList()
            }
            names.forEach { words ->
                assertWithMessage("what_it_opens names $kind with one of $words")
                    .that(words.any { it in sentence }).isTrue()
            }
        }
    }

    // ---------------------------------------------------------------

    /**
     * Every renderer the registry names has to be in the APK. Read from the built
     * assets, because that is what actually ships.
     */
    @Test
    fun everyViewerPageIsPackagedIntoTheAssets() {
        FileKind.entries.filter { it.page.isNotEmpty() }.forEach { kind ->
            val opened = runCatching {
                context.assets.open("viewer/${kind.page}").use { it.read() }
            }.isSuccess
            assertThat("${kind.page} is in the assets: $opened")
                .isEqualTo("${kind.page} is in the assets: true")
        }
    }
}
