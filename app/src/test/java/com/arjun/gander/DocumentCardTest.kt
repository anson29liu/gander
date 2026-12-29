package com.arjun.gander

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * The viewer's side of the cards a page puts up in place of a document: the one saying it could not
 * be shown, which takes the document's actions away and offers the file to another app, and the
 * one for a format this fork doesn't open, which has nothing to search.
 *
 * The WebView is Robolectric's, so no page runs here. The page's half is in
 * tests/viewer/test_status_card.py and test_unsupported.py.
 */
@RunWith(AndroidJUnit4::class)
class DocumentCardTest {

    @get:Rule val closing = ClosesActivities()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FixtureProvider.install()
    }

    /** The viewer for [fixture], from another app, its page loaded and handed the channel unless not [finished]. */
    private fun open(fixture: String, finished: Boolean = true): ActivityController<ViewerActivity> =
        closing.openViewer(fixture).also { if (finished) it.get().pageLoads() }

    private val ViewerActivity.menu get() = findViewById<MaterialToolbar>(R.id.toolbar).menu

    private fun ViewerActivity.shows(id: Int) = menu.findItem(id).isVisible

    @Test
    fun aDocumentThatFailedLosesWhatWouldActOnIt() {
        val viewer = open("report.docx").get()
        viewer.pageSays("page 1 3")
        assertThat(viewer.shows(R.id.action_search)).isTrue()
        assertThat(viewer.shows(R.id.action_night_mode)).isTrue()
        assertThat(viewer.shows(R.id.action_go_to_page)).isTrue()

        viewer.pageSays("failed")

        for (gone in listOf(
            R.id.action_search, R.id.action_night_mode, R.id.action_print,
            R.id.action_go_to_page, R.id.action_contents,
        )) {
            assertThat(viewer.shows(gone)).isFalse()
        }
        // The file is still there to hand on
        assertThat(viewer.shows(R.id.action_share)).isTrue()
        assertThat(viewer.shows(R.id.action_save_copy)).isTrue()
    }

    @Test
    fun theCardsButtonOffersTheFileToTheOtherAppsThatOpenIt() {
        val viewer = open("report.docx").get()
        viewer.pageSays("failed", "elsewhere")

        val chooser = shadowOf(viewer).nextStartedActivity
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val view = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertThat(view.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(view.data).isEqualTo(FixtureProvider.uriFor("report.docx"))
        assertThat(view.type).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        assertThat(view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList()
        assertThat(excluded).contains(ComponentName(context, ViewerActivity::class.java))
    }

    /** Only the card that has the button may ask for the file to be sent elsewhere. */
    @Test
    fun aDocumentStillShownCannotBeSentElsewhere() {
        val viewer = open("report.docx").get()
        viewer.pageSays("elsewhere")
        assertThat(shadowOf(viewer).nextStartedActivity).isNull()
    }

    /** The note over a PowerPoint 97-2003 outline has the button too, once the prose page says it drew one. */
    @Test
    fun anOutlinesNoteOffersTheFileToTheOtherAppsThatOpenIt() {
        val viewer = open("outline.ppt").get()
        viewer.pageSays("outline", "elsewhere")

        val chooser = shadowOf(viewer).nextStartedActivity
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val view = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertThat(view.data).isEqualTo(FixtureProvider.uriFor("outline.ppt"))
    }

    /** Only the prose page draws an outline, so no other page can claim one to send the file on. */
    @Test
    fun aPageThatIsNotTheProsePageCannotClaimAnOutline() {
        val viewer = open("report.docx").get()
        viewer.pageSays("outline", "elsewhere")
        assertThat(shadowOf(viewer).nextStartedActivity).isNull()
    }

    @Test
    fun theUnknownFormatCardHasNothingToSearch() {
        // Not even while the card's page is still loading
        assertThat(open("opaque.xyz", finished = false).get().shows(R.id.action_search)).isFalse()

        val viewer = open("opaque.xyz").get()
        assertThat(shadowOf(viewer.web).lastLoadedUrl).contains("/unsupported.html")
        assertThat(viewer.shows(R.id.action_search)).isFalse()
        assertThat(viewer.shows(R.id.action_night_mode)).isFalse()
        // The file itself can still be handed on
        assertThat(viewer.shows(R.id.action_share)).isTrue()
        assertThat(viewer.shows(R.id.action_save_copy)).isTrue()
    }
}
