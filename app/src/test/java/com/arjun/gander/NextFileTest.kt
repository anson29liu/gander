package com.arjun.gander

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executor
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/** Next file and Previous file: which Office files they go to, and how the viewer offers them. */
@RunWith(AndroidJUnit4::class)
class NextFileTest {

    @get:Rule val closing = ClosesActivities()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private val folder = listOf(
        ChildDoc("d/f.docx", "f.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 60, 6),
        ChildDoc("d/b.xlsx", "b.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 20, 2),
        ChildDoc("d/c.jpg", "c.jpg", "image/jpeg", 30, 3),
        ChildDoc("d/sub", "sub", MIME_DIR, 0, 9),
        ChildDoc("d/a.docx", "a.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 1),
        ChildDoc("d/d.zip", "d.zip", "application/zip", 40, 4),
        ChildDoc("d/.e.docx", ".e.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 45, 5),
        ChildDoc("d/e.xyz", "e.xyz", "application/octet-stream", 50, 5),
        ChildDoc("d/clip.pptx", "clip.pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", 35, 7),
    )

    private fun around(docId: String, order: Settings.SortOrder = Settings.SortOrder.NAME_AZ) =
        neighboursIn(folder, docId, order)!!.let { it.previous?.name to it.next?.name }

    /** Past a photo, a folder, a zip, a hidden file and one of no format this fork opens, in the home screen's order. */
    @Test
    fun theFilesEitherSideAreTheNearestOfficeOnes() {
        assertThat(around("d/a.docx")).isEqualTo(null to "b.xlsx")
        assertThat(around("d/b.xlsx")).isEqualTo("a.docx" to "clip.pptx")
        assertThat(around("d/clip.pptx")).isEqualTo("b.xlsx" to "f.docx")
        assertThat(around("d/f.docx")).isEqualTo("clip.pptx" to null)
    }

    @Test
    fun theyFollowTheOrderTheFolderIsSortedIn() {
        assertThat(around("d/b.xlsx", Settings.SortOrder.NAME_ZA)).isEqualTo("clip.pptx" to "a.docx")
        assertThat(around("d/b.xlsx", Settings.SortOrder.NEWEST)).isEqualTo("f.docx" to "a.docx")
        assertThat(around("d/clip.pptx", Settings.SortOrder.LARGEST)).isEqualTo("f.docx" to "b.xlsx")
    }

    /** A file this fork can only show a card for is still somewhere to step on from. */
    @Test
    fun aFileNotSteppedToStillHasFilesEitherSide() {
        assertThat(around("d/e.xyz")).isEqualTo("clip.pptx" to "f.docx")
        assertThat(neighboursIn(folder, "d/gone.docx", Settings.SortOrder.NAME_AZ)).isNull()
        assertThat(neighboursIn(listOf(folder[0]), "d/f.docx", Settings.SortOrder.NAME_AZ)!!.any).isFalse()
    }

    // ---------------------------------------------------------------
    // In the viewer
    // ---------------------------------------------------------------

    private fun docsFolder(vararg children: ChildDoc = folder.toTypedArray()): Uri {
        val docs = FakeDocumentsProvider.install().folder("d", "d", *children)
        children.forEach {
            val fixture = when (it.name.substringAfterLast('.')) {
                "xlsx" -> "budget.xlsx"
                "pptx" -> "deck.pptx"
                else -> "report.docx"
            }
            docs.contents(it.docId, Fixtures.bytes(fixture))
        }
        return FakeDocumentsProvider.treeUri("d")
    }

    private fun openedFrom(tree: Uri, docId: String, listedIn: String? = null): ActivityController<ViewerActivity> {
        val intent = Intent()
            .setComponent(ComponentName(context, ViewerActivity.INTERNAL_VIEWER))
            .setData(DocumentsContract.buildDocumentUriUsingTree(tree, docId))
            .putExtra(ViewerActivity.EXTRA_FOLDER, listedIn)
        val controller = closing.build(ViewerActivity::class.java, intent)
        controller.get().documentLoader = Executor { it.run() }
        return controller.setup().also { shadowOf(Looper.getMainLooper()).idle() }
    }

    private val ViewerActivity.menu get() = findViewById<MaterialToolbar>(R.id.toolbar).menu

    private fun ViewerActivity.offers(id: Int): Boolean? = menu.findItem(id).let { if (!it.isVisible) null else it.isEnabled }

    @Test
    fun aDocumentFromAnAddedFolderStepsToTheNextFileInAViewerOfItsOwn() {
        val tree = docsFolder()
        val viewer = openedFrom(tree, "d/b.xlsx").get()
        assertThat(viewer.offers(R.id.action_next_file)).isTrue()
        assertThat(viewer.offers(R.id.action_previous_file)).isTrue()

        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)

        val started = shadowOf(viewer).nextStartedActivity
        assertThat(started.component?.className).isEqualTo(ViewerActivity.INTERNAL_VIEWER)
        assertThat(started.data).isEqualTo(DocumentsContract.buildDocumentUriUsingTree(tree, "d/clip.pptx"))
        assertThat(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        // In place of this one, so Back goes to the folder rather than through every file seen
        assertThat(viewer.isFinishing).isTrue()
    }

    /** The viewer is gone a moment after the first tap, and a second must not open a second viewer over the next file. */
    @Test
    fun aQuickSecondTapOpensOnlyOneViewer() {
        val viewer = openedFrom(docsFolder(), "d/b.xlsx").get()

        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        viewer.menu.performIdentifierAction(R.id.action_previous_file, 0)

        assertThat(shadowOf(viewer).nextStartedActivity).isNotNull()
        assertThat(shadowOf(viewer).nextStartedActivity).isNull()
    }

    /** The next viewer is told the folder too, so a provider that can't say where its files are can be stepped through. */
    @Test
    fun theFolderAFileWasListedInGoesOnToTheNextFile() {
        val viewer = openedFrom(docsFolder(), "d/b.xlsx", listedIn = "d").get()
        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        assertThat(shadowOf(viewer).nextStartedActivity.getStringExtra(ViewerActivity.EXTRA_FOLDER)).isEqualTo("d")
    }

    /**
     * A folder from a provider that never implemented findDocumentPath, as DocumentsProvider leaves
     * it, holding two files and a folder of three more.
     */
    private fun folderOfAPathlessProvider(): Uri {
        val top = listOf(ChildDoc("d/b.xlsx", "b.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 20, 2), ChildDoc("d/f.docx", "f.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 60, 6))
        val inside = listOf("x", "y", "z").map { ChildDoc("d/sub/$it.docx", "$it.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1, 1) }
        val docs = FakeDocumentsProvider.install().apply { findsPaths = false }
            .folder("d", "d", *top.toTypedArray(), ChildDoc("d/sub", "sub", MIME_DIR, 0, 9))
            .folder("d/sub", "sub", *inside.toTypedArray())
        (top + inside).forEach { docs.contents(it.docId, Fixtures.bytes("report.docx")) }
        return FakeDocumentsProvider.treeUri("d")
    }

    /** Opened from Recents, which keeps no folder, a file at the top of the added folder is found there. */
    @Test
    fun aProviderThatCannotSayWhereAFileIsStillStepsThroughTheAddedFolder() {
        val tree = folderOfAPathlessProvider()
        val viewer = openedFrom(tree, "d/b.xlsx").get()
        assertThat(viewer.offers(R.id.action_next_file)).isTrue()
        assertThat(viewer.offers(R.id.action_previous_file)).isFalse()

        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        assertThat(shadowOf(viewer).nextStartedActivity.data).isEqualTo(DocumentsContract.buildDocumentUriUsingTree(tree, "d/f.docx"))
    }

    @Test
    fun aProviderThatCannotSayWhereAFileIsStepsThroughTheFolderItWasListedIn() {
        val tree = folderOfAPathlessProvider()
        val viewer = openedFrom(tree, "d/sub/y.docx", listedIn = "d/sub").get()
        assertThat(viewer.offers(R.id.action_next_file)).isTrue()
        assertThat(viewer.offers(R.id.action_previous_file)).isTrue()

        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        assertThat(shadowOf(viewer).nextStartedActivity.data).isEqualTo(DocumentsContract.buildDocumentUriUsingTree(tree, "d/sub/z.docx"))
    }

    @Test
    fun previousFileGoesBack() {
        val tree = docsFolder()
        val viewer = openedFrom(tree, "d/b.xlsx").get()
        viewer.menu.performIdentifierAction(R.id.action_previous_file, 0)
        assertThat(shadowOf(viewer).nextStartedActivity.data)
            .isEqualTo(DocumentsContract.buildDocumentUriUsingTree(tree, "d/a.docx"))
    }

    /** Greyed rather than gone, so the reader can see it is the end of the folder and not a missing feature. */
    @Test
    fun theLastFileHasNextFileGreyed() {
        val viewer = openedFrom(docsFolder(), "d/f.docx").get()
        assertThat(viewer.offers(R.id.action_next_file)).isFalse()
        assertThat(viewer.offers(R.id.action_previous_file)).isTrue()

        viewer.menu.performIdentifierAction(R.id.action_next_file, 0)
        assertThat(shadowOf(viewer).nextStartedActivity).isNull()
        assertThat(viewer.isFinishing).isFalse()
    }

    @Test
    fun nothingIsOfferedForAFileAloneInItsFolder() {
        val alone = openedFrom(docsFolder(folder[0]), "d/f.docx").get()
        assertThat(alone.offers(R.id.action_next_file)).isNull()
        assertThat(alone.offers(R.id.action_previous_file)).isNull()
    }

    /** Opened any other way, Android shares that one file with Gander and no folder with it. */
    @Test
    fun aFileFromAnotherAppHasNoNextFile() {
        val uri = DocumentsContract.buildDocumentUriUsingTree(docsFolder(), "d/b.xlsx")
        val intent = Intent(context, ViewerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        val controller = closing.build(ViewerActivity::class.java, intent)
        controller.get().documentLoader = Executor { it.run() }
        val viewer = controller.setup().also { shadowOf(Looper.getMainLooper()).idle() }.get()
        assertThat(viewer.offers(R.id.action_next_file)).isNull()
    }
}
