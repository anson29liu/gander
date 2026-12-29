package com.arjun.gander

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowDialog

/**
 * The home screen: recents, granted folders, and the first-run explainer.
 *
 * The folder read normally happens on a background thread, which would make
 * every assertion here a race. [directExecutor] runs it inline instead, so a
 * test asserts on a screen that has finished drawing.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule val closing = ClosesActivities()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FixtureProvider.install()
    }

    /**
     * Lets any Undo bar run out. Material queues bars in one object for the whole process, and a
     * bar left up at the end of a test would hold the next test's bar back until it had gone.
     */
    @After
    fun tearDown() {
        shadowOf(context.mainLooper).idleFor(Duration.ofSeconds(10))
    }

    /** Runs everything submitted to it on the calling thread, or as [direct] says. */
    private fun directExecutor(direct: Executor = Executor { it.run() }): ExecutorService {
        return object : AbstractExecutorService() {
            override fun execute(command: Runnable) = direct.execute(command)
            override fun shutdown() = Unit
            override fun shutdownNow() = emptyList<Runnable>()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
    }

    private fun home(state: Bundle? = null): ActivityController<MainActivity> {
        val controller = closing.build(MainActivity::class.java)
        controller.get().loader = directExecutor()
        return controller.create(state).start().resume().visible().also {
            shadowOf(context.mainLooper).idle()
        }
    }

    private fun ActivityController<MainActivity>.list(): RecyclerView =
        get().findViewById(R.id.list)

    private fun ActivityController<MainActivity>.welcome(): View =
        get().findViewById(R.id.welcome)

    /** Every row's title, read off the adapter through a bound holder. */
    private fun ActivityController<MainActivity>.rowTitles(): List<String> {
        val rv = list()
        val adapter = rv.adapter!!
        return (0 until adapter.itemCount).mapNotNull { position ->
            val type = adapter.getItemViewType(position)
            val holder = adapter.createViewHolder(rv, type)
            adapter.bindViewHolder(holder, position)
            holder.itemView.findViewById<TextView>(R.id.title)?.text?.toString()
                ?: holder.itemView.findViewById<TextView>(R.id.headerText)?.text?.toString()
        }
    }

    private fun granted(fixture: String, name: String) {
        val uri = FixtureProvider.uriFor(fixture)
        context.contentResolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        Recents.add(context, uri, name)
    }

    // ---------------------------------------------------------------
    // First run
    // ---------------------------------------------------------------

    /**
     * Nothing opened and no folder granted, so there is nothing to list. The
     * explainer takes the whole screen rather than an empty list taking it.
     */
    @Test
    fun aFirstRunShowsTheExplainerInsteadOfAnEmptyList() {
        val controller = home()
        assertThat(controller.welcome().visibility).isEqualTo(View.VISIBLE)
        assertThat(controller.list().visibility).isEqualTo(View.GONE)
    }

    @Test
    fun theExplainerShowsEveryKindGanderOfficeOpens() {
        val grid = home().get().findViewById<ViewGroup>(R.id.formatGrid)
        assertThat(grid.childCount).isEqualTo(WELCOME_BADGES.size)
        val labels = (0 until grid.childCount)
            .map { (grid.getChildAt(it) as TextView).text.toString() }
        assertThat(labels).containsExactlyElementsIn(WELCOME_BADGES.map { it.first }).inOrder()
    }

    /**
     * TalkBack reads one sentence for the grid rather than walking three tiles
     * that mean nothing one at a time.
     */
    @Test
    fun theExplainerGridIsOneStopForAScreenReader() {
        val grid = home().get().findViewById<ViewGroup>(R.id.formatGrid)
        assertThat(grid.contentDescription.toString())
            .isEqualTo(context.getString(R.string.what_it_opens))
    }

    /**
     * Neither button opens a file from another app, so a first run is told that route too,
     * not only About.
     */
    @Test
    fun theExplainerSaysHowToOpenAFileFromAFileManager() {
        val tip = home().welcome().findViewById<TextView>(R.id.openWithHint)
        assertThat(tip.text.toString()).isEqualTo(context.getString(R.string.open_with_hint))
        assertThat(tip.isShown).isTrue()
    }

    @Test
    fun theExplainerGoesOnceSomethingHasBeenOpened() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()
        assertThat(controller.welcome().visibility).isEqualTo(View.GONE)
        assertThat(controller.list().visibility).isEqualTo(View.VISIBLE)
    }

    /** The tip goes with the explainer, so the list ends with it instead. */
    @Test
    fun theListEndsWithTheOpenWithTipOnceTheExplainerHasGone() {
        granted("report.docx", "Alder Court.docx")
        val rv = home().list()
        val adapter = rv.adapter!!
        val last = adapter.itemCount - 1
        val holder = adapter.createViewHolder(rv, adapter.getItemViewType(last))
        adapter.bindViewHolder(holder, last)

        assertThat(holder.itemView.findViewById<TextView>(R.id.hintText)?.text?.toString())
            .isEqualTo(context.getString(R.string.open_with_hint))
    }

    // ---------------------------------------------------------------
    // Recents
    // ---------------------------------------------------------------

    @Test
    fun recentsAreListedNewestFirstUnderTheirOwnHeading() {
        granted("report.docx", "Alder Court.docx")
        granted("budget.xlsx", "Q3 Budget.xlsx")

        val titles = home().rowTitles()

        assertThat(titles).contains(context.getString(R.string.recent_files))
        assertThat(titles.filter { it.contains('.') })
            .containsExactly("Q3 Budget.xlsx", "Alder Court.docx").inOrder()
    }

    @Test
    fun aRecentWhoseGrantIsGoneDropsOffTheScreen() {
        granted("report.docx", "Alder Court.docx")
        granted("budget.xlsx", "Q3 Budget.xlsx")
        context.contentResolver.releasePersistableUriPermission(
            FixtureProvider.uriFor("budget.xlsx"), Intent.FLAG_GRANT_READ_URI_PERMISSION
        )

        val titles = home().rowTitles()

        assertThat(titles).contains("Alder Court.docx")
        assertThat(titles).doesNotContain("Q3 Budget.xlsx")
    }

    /** Tapping a recent opens it in the viewer, with a read grant attached. */
    @Test
    fun tappingARecentOpensItInTheViewer() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()
        controller.clickRow("Alder Court.docx")

        val started = shadowOf(controller.get()).nextStartedActivity
        assertThat(started.component!!.className).isEqualTo(ViewerActivity.INTERNAL_VIEWER)
        assertThat(started.data.toString()).contains("report.docx")
        assertThat(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
    }

    /**
     * A back swipe shows this screen as it was last drawn on its way out, so a tap still
     * fading when a document opened came back lit. The press has to be gone by the pause;
     * clearing it on the way back in was tried on a phone and changed nothing.
     */
    @Test
    fun aTapHighlightIsGoneBeforeTheScreenLeaves() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()
        val list = controller.list()
        val rows = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.isClickable }
        assertThat(rows).isNotEmpty()
        rows.forEach { it.isPressed = true }

        controller.pause()

        assertThat(rows.filter { it.isPressed }).isEmpty()
    }

    // ---------------------------------------------------------------
    // Layout
    // ---------------------------------------------------------------

    @Test
    fun aPhoneListsInOneColumn() {
        val manager = home().list().layoutManager as GridLayoutManager
        assertThat(manager.spanCount).isEqualTo(1)
    }

    /**
     * A tablet gets two columns of files, which is the whole of the tablet
     * layout: one integer overridden in values-sw600dp.
     */
    @Test
    @Config(qualifiers = "sw600dp")
    fun aTabletListsInTwoColumns() {
        val manager = home().list().layoutManager as GridLayoutManager
        assertThat(manager.spanCount).isEqualTo(2)
    }

    /**
     * Headings span the full width whatever the column count, and so does an
     * out-of-range position: the layout manager asks about positions mid-update
     * and a cell-shaped guess would throw where a heading-shaped one reflows.
     */
    @Test
    @Config(qualifiers = "sw600dp")
    fun headingsAndOutOfRangePositionsSpanTheWholeWidth() {
        granted("report.docx", "Alder Court.docx")
        val manager = home().list().layoutManager as GridLayoutManager
        // position 0 is the Recents heading
        assertThat(manager.spanSizeLookup.getSpanSize(0)).isEqualTo(2)
        assertThat(manager.spanSizeLookup.getSpanSize(9999)).isEqualTo(2)
    }

    // ---------------------------------------------------------------
    // State across a rotation
    // ---------------------------------------------------------------

    /** Grants a folder holding one subfolder and two files, and answers its tree URI. */
    private fun grantedFolder(write: Boolean = false): android.net.Uri {
        FakeDocumentsProvider.install()
            .folder(
                "root", "Documents",
                ChildDoc("sub", "Leases", MIME_DIR, 0, 0),
                ChildDoc("f1", "zeta.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 2048, 0),
                ChildDoc("f2", "alpha.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1024, 0),
                ChildDoc("f3", ".hidden.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 512, 0),
            )
        val tree = FakeDocumentsProvider.treeUri()
        context.contentResolver.takePersistableUriPermission(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        )
        return tree
    }

    /** The viewer is told which folder a file was listed in, for Next file where the provider can't say. */
    @Test
    fun aFolderFileOpensWithTheFolderItWasListedIn() {
        FakeDocumentsProvider.install()
            .folder("root", "Documents", ChildDoc("sub", "Leases", MIME_DIR, 0, 0))
            .folder("sub", "Leases", ChildDoc("sub/lease.docx", "lease.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1024, 0))
        val tree = FakeDocumentsProvider.treeUri()
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val controller = home()
        controller.clickRow("Documents")
        controller.clickRow("Leases")
        controller.clickRow("lease.docx")

        val started = shadowOf(controller.get()).nextStartedActivity
        assertThat(started.data).isEqualTo(DocumentsContract.buildDocumentUriUsingTree(tree, "sub/lease.docx"))
        assertThat(started.getStringExtra(ViewerActivity.EXTRA_FOLDER)).isEqualTo("sub")
    }

    /** A folder whose provider can't say what is in it says so, rather than that it is empty, and is asked again. */
    @Test
    fun aFolderThatCannotBeReadSaysSoAndIsReadAgainNextTime() {
        val docs = FakeDocumentsProvider.install()
            .folder("root", "Documents", ChildDoc("sub", "Leases", MIME_DIR, 0, 0))
            .folder("sub", "Leases", ChildDoc("sub/lease.docx", "lease.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1024, 0))
        docs.unreadable += "sub"
        context.contentResolver.takePersistableUriPermission(FakeDocumentsProvider.treeUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val controller = home()
        controller.clickRow("Documents")
        controller.clickRow("Leases")
        val rv = controller.list()
        assertThat(rv.adapter!!.itemCount).isEqualTo(1)
        val holder = rv.adapter!!.createViewHolder(rv, rv.adapter!!.getItemViewType(0))
        rv.adapter!!.bindViewHolder(holder, 0)
        assertThat(holder.itemView.findViewById<TextView>(R.id.hintText)?.text?.toString())
            .isEqualTo(context.getString(R.string.folder_unreadable))

        // A letter typed narrows what was read without reading the folder again, unless it wasn't read
        controller.search("l")
        docs.unreadable.clear()
        controller.searchBox().setText("lease")
        shadowOf(context.mainLooper).idle()
        assertThat(controller.rowTitles()).containsExactly("lease.docx")
    }

    /** Clicks the first row whose title is [title]. */
    private fun ActivityController<MainActivity>.clickRow(title: String) {
        boundRow(title).performClick()
        shadowOf(context.mainLooper).idle()
    }

    @Test
    fun aGrantedFolderIsListedUnderItsProviderGivenName() {
        grantedFolder()
        val titles = home().rowTitles()
        assertThat(titles).contains(context.getString(R.string.folders))
        assertThat(titles).contains("Documents")
    }

    /** A provider that can't answer yet, as a cloud app not signed in, is asked for the name again. */
    @Test
    fun aFolderWhoseNameCouldNotBeReadGetsItOnceItsProviderAnswers() {
        val docs = FakeDocumentsProvider.install().folder("root", "Documents")
        docs.unreadable += "root"
        context.contentResolver.takePersistableUriPermission(FakeDocumentsProvider.treeUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val controller = home()
        assertThat(controller.rowTitles()).contains("root")

        docs.unreadable.clear()
        controller.pause().resume()
        shadowOf(context.mainLooper).idle()

        assertThat(controller.rowTitles()).contains("Documents")
        assertThat(controller.rowTitles()).doesNotContain("root")
    }

    /** Directories first, then files by name, and dotfiles nowhere. */
    @Test
    fun openingAFolderListsItInOrderWithDotfilesHidden() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")

        val titles = controller.rowTitles()

        assertThat(titles).containsAtLeast("Leases", "alpha.docx", "zeta.docx").inOrder()
        assertThat(titles).doesNotContain(".hidden.docx")
    }

    /** Inside a folder the toolbar names it, and the wordmark stands down. */
    @Test
    fun theToolbarNamesTheFolderYouAreIn() {
        grantedFolder()
        val controller = home()
        val toolbar = controller.get()
            .findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        assertThat(toolbar.title.isNullOrEmpty()).isTrue()

        controller.clickRow("Documents")

        assertThat(toolbar.title.toString()).isEqualTo("Documents")
        assertThat(controller.get().findViewById<View>(R.id.lockup).visibility)
            .isEqualTo(View.GONE)
    }

    /**
     * A tablet is rotated constantly, and losing your place three folders deep
     * on every turn is where this was found.
     */
    @Test
    fun theFolderYouAreInSurvivesARotation() {
        grantedFolder()
        val first = home()
        first.clickRow("Documents")

        val state = Bundle()
        first.saveInstanceState(state)
        assertThat(state.getStringArrayList("stack.treeUris")).hasSize(1)
        assertThat(state.getStringArrayList("stack.labels")).containsExactly("Documents")

        val second = home(state)

        val toolbar = second.get()
            .findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        assertThat(toolbar.title.toString()).isEqualTo("Documents")
        assertThat(second.rowTitles()).contains("alpha.docx")
    }

    // ---------------------------------------------------------------
    // Removal
    // ---------------------------------------------------------------

    /** The row titled [title] as the list has laid it out on screen. */
    private fun ActivityController<MainActivity>.shownRow(title: String): View {
        val rv = list()
        return (0 until rv.childCount).map { rv.getChildAt(it) }.first {
            it.findViewById<TextView>(R.id.title)?.text?.toString() == title
        }
    }

    /**
     * Drags the row titled [title] towards the end by [fraction] of its width and lets go, as a
     * finger would, through the ItemTouchHelper the list really has. [stepMs] apart, the moves
     * are fast enough to count as a fling at 16 and too slow for one at 150. Answers how far the
     * row went while it was held.
     *
     * The list is drawn after every step, because the helper moves a row as it draws it, and
     * nothing draws here unless asked.
     */
    private fun ActivityController<MainActivity>.swipeRow(
        title: String,
        fraction: Float = 0.8f,
        stepMs: Long = 16,
    ): Float {
        val rv = list()
        val row = shownRow(title)
        val canvas = Canvas(Bitmap.createBitmap(rv.width, rv.height, Bitmap.Config.ARGB_8888))
        val y = row.top + row.height / 2f
        val from = row.left + row.width * 0.1f
        val to = from + row.width * fraction
        val down = SystemClock.uptimeMillis()
        var time = down
        var furthest = 0f
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, time, action, x, y, 0)
            rv.dispatchTouchEvent(event)
            event.recycle()
            shadowOf(context.mainLooper).idleFor(Duration.ofMillis(stepMs))
            rv.draw(canvas)
            furthest = maxOf(furthest, abs(row.translationX))
            time += stepMs
        }
        send(MotionEvent.ACTION_DOWN, from)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, from + (to - from) * step / 10)
        send(MotionEvent.ACTION_UP, to)
        // The row flies off, or back, and a swipe is reported once it has gone
        shadowOf(context.mainLooper).idleFor(Duration.ofSeconds(1))
        rv.draw(canvas)
        return furthest
    }

    private fun latestDialog(): AlertDialog? =
        ShadowDialog.getLatestDialog() as? AlertDialog

    private fun AlertDialog.title(): String =
        findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString()

    private fun persistedUris(): List<String> =
        context.contentResolver.persistedUriPermissions.map { it.uri.toString() }

    private fun ActivityController<MainActivity>.undo(): View? =
        get().findViewById(com.google.android.material.R.id.snackbar_action)

    private fun answer(which: Int) {
        latestDialog()!!.getButton(which).performClick()
        shadowOf(context.mainLooper).idle()
    }

    /** Long enough for the Undo bar to have come and gone. */
    private fun waitOutTheUndoBar() {
        shadowOf(context.mainLooper).idleFor(Duration.ofSeconds(6))
    }

    /** Issue #39: holding a recent file removed it on the spot, and was easy to do by accident. */
    @Test
    fun holdingARowRemovesNothing() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()

        controller.shownRow("Alder Court.docx").performLongClick()
        shadowOf(context.mainLooper).idle()

        assertThat(latestDialog()).isNull()
        assertThat(controller.rowTitles()).contains("Alder Court.docx")
    }

    /** Swiped past halfway, the row is asked about, and nothing has gone yet. */
    @Test
    fun swipingARecentAwayAsksFirst() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()

        assertThat(controller.swipeRow("Alder Court.docx")).isGreaterThan(0f)

        val dialog = latestDialog()
        assertThat(dialog?.isShowing).isTrue()
        assertThat(dialog!!.title()).isEqualTo(context.getString(R.string.remove_recent_title))
        assertThat(persistedUris()).contains(FixtureProvider.uriFor("report.docx").toString())
    }

    /** Let go short of halfway, and slowly, the row springs back and nothing is asked. */
    @Test
    fun aShortSwipeSpringsBack() {
        granted("report.docx", "Alder Court.docx")
        val controller = home()

        val moved = controller.swipeRow("Alder Court.docx", fraction = 0.3f, stepMs = 150)

        assertThat(moved).isGreaterThan(0f)
        assertThat(latestDialog()).isNull()
        assertThat(controller.shownRow("Alder Court.docx").translationX).isEqualTo(0f)
    }

    /**
     * Headings, hints and Add a folder stay put under a swipe. Removable rows offer Remove to a
     * screen reader, which cannot swipe a row, and the rest offer nothing.
     */
    @Test
    fun onlyRowsThatCanBeRemovedMove() {
        grantedFolder()
        val controller = home()

        assertThat(controller.swipeRow(context.getString(R.string.add_folder))).isEqualTo(0f)
        assertThat(latestDialog()).isNull()

        val dismiss = AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id
        val folder = controller.shownRow("Documents").createAccessibilityNodeInfo()!!
            .actionList.firstOrNull { it.id == dismiss }
        assertThat(folder?.label.toString()).isEqualTo(context.getString(R.string.remove))
        val add = controller.shownRow(context.getString(R.string.add_folder))
            .createAccessibilityNodeInfo()!!.actionList.firstOrNull { it.id == dismiss }
        assertThat(add).isNull()
    }

    /** Remove, from a screen reader's list of actions, asks as the swipe does. */
    @Test
    fun aScreenReaderCanRemoveARowToo() {
        grantedFolder()
        val controller = home()

        controller.shownRow("Documents").performAccessibilityAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.id, null
        )
        shadowOf(context.mainLooper).idle()

        assertThat(latestDialog()!!.title()).isEqualTo(context.getString(R.string.remove_folder_title))
    }

    /**
     * Removed, the row goes at once, but the file's grant stays until the Undo bar has gone, since
     * Android cannot give one back.
     */
    @Test
    fun aRemovedRecentKeepsItsGrantUntilTheUndoBarGoes() {
        granted("report.docx", "Alder Court.docx")
        val file = FixtureProvider.uriFor("report.docx").toString()
        val controller = home()

        controller.swipeRow("Alder Court.docx")
        answer(AlertDialog.BUTTON_POSITIVE)

        assertThat(controller.rowTitles()).doesNotContain("Alder Court.docx")
        assertThat(controller.undo()?.isShown).isTrue()
        assertThat(persistedUris()).contains(file)

        waitOutTheUndoBar()

        assertThat(persistedUris()).doesNotContain(file)
        assertThat(Recents.all(context).map { it.name }).doesNotContain("Alder Court.docx")
    }

    @Test
    fun undoPutsTheRowBackWithItsGrant() {
        granted("report.docx", "Alder Court.docx")
        val file = FixtureProvider.uriFor("report.docx").toString()
        val controller = home()
        controller.swipeRow("Alder Court.docx")
        answer(AlertDialog.BUTTON_POSITIVE)

        controller.undo()!!.performClick()
        shadowOf(context.mainLooper).idle()
        waitOutTheUndoBar()

        assertThat(controller.rowTitles()).contains("Alder Court.docx")
        assertThat(persistedUris()).contains(file)
    }

    /** Clear all, on the Recent files heading, or null where it isn't offered. */
    private fun ActivityController<MainActivity>.clearAll(): View? {
        val rv = list()
        return (0 until rv.childCount).firstNotNullOfOrNull {
            rv.getChildAt(it).findViewById<View>(R.id.headerAction)?.takeIf(View::isShown)
        }
    }

    /** Issue #108: a long list went one swipe at a time. The question comes first, and Undo after, as for one file. */
    @Test
    fun clearAllTakesEveryRecentOnceTheUndoBarGoes() {
        granted("report.docx", "Alder Court.docx")
        granted("budget.xlsx", "Q3 Budget.xlsx")
        val tree = grantedFolder()
        val controller = home()

        controller.clearAll()!!.performClick()
        shadowOf(context.mainLooper).idle()
        assertThat(latestDialog()!!.title()).isEqualTo(context.getString(R.string.clear_recents_title))
        assertThat(controller.rowTitles()).contains("Q3 Budget.xlsx")
        answer(AlertDialog.BUTTON_POSITIVE)

        assertThat(controller.rowTitles()).containsNoneOf("Alder Court.docx", "Q3 Budget.xlsx")
        assertThat(controller.clearAll()).isNull()
        assertThat(persistedUris()).hasSize(3)

        waitOutTheUndoBar()

        assertThat(Recents.all(context)).isEmpty()
        // The folder stays, on the screen and under its grant
        assertThat(controller.rowTitles()).contains("Documents")
        assertThat(persistedUris()).containsExactly(tree.toString())
    }

    @Test
    fun undoingClearAllBringsEveryRecentBack() {
        granted("report.docx", "Alder Court.docx")
        granted("budget.xlsx", "Q3 Budget.xlsx")
        val controller = home()
        controller.clearAll()!!.performClick()
        answer(AlertDialog.BUTTON_POSITIVE)

        controller.undo()!!.performClick()
        shadowOf(context.mainLooper).idle()
        waitOutTheUndoBar()

        assertThat(controller.rowTitles()).containsAtLeast("Q3 Budget.xlsx", "Alder Court.docx").inOrder()
        assertThat(persistedUris()).hasSize(2)
    }

    @Test
    fun cancellingClearAllKeepsEveryRecent() {
        granted("report.docx", "Alder Court.docx")
        granted("budget.xlsx", "Q3 Budget.xlsx")
        val controller = home()
        controller.clearAll()!!.performClick()

        answer(AlertDialog.BUTTON_NEGATIVE)
        waitOutTheUndoBar()

        assertThat(controller.rowTitles()).containsAtLeast("Q3 Budget.xlsx", "Alder Court.docx")
        assertThat(persistedUris()).hasSize(2)
    }

    /** One file is as quickly swiped away, and the Folders heading has nothing to clear. */
    @Test
    fun clearAllIsOfferedOnlyForMoreThanOneRecent() {
        granted("report.docx", "Alder Court.docx")
        grantedFolder()
        assertThat(home().clearAll()).isNull()
    }

    /** A bar nobody is looking at can no longer be answered, so the removal goes through. */
    @Test
    fun leavingTheScreenCarriesARemovalOut() {
        granted("report.docx", "Alder Court.docx")
        val file = FixtureProvider.uriFor("report.docx").toString()
        val controller = home()
        controller.swipeRow("Alder Court.docx")
        answer(AlertDialog.BUTTON_POSITIVE)

        controller.pause().stop()

        assertThat(persistedUris()).doesNotContain(file)
    }

    /** The file or folder stays where it is, and the grant with it, and so does the row. */
    @Test
    fun cancellingKeepsTheRowAndItsGrant() {
        val tree = grantedFolder()
        val controller = home()
        controller.swipeRow("Documents")

        answer(AlertDialog.BUTTON_NEGATIVE)
        shadowOf(context.mainLooper).idleFor(Duration.ofSeconds(1))
        val rv = controller.list()
        rv.draw(Canvas(Bitmap.createBitmap(rv.width, rv.height, Bitmap.Config.ARGB_8888)))

        assertThat(persistedUris()).contains(tree.toString())
        assertThat(controller.rowTitles()).contains("Documents")
        // Back in its place, not left off the side of the screen
        assertThat(controller.shownRow("Documents").translationX).isEqualTo(0f)
    }

    /**
     * A folder added on a build that could rename files was granted write access as well as read.
     * Removing it gave back the read half only, and the write half stayed, out of sight: the list
     * shows read grants alone, so nothing on screen could reach it again.
     */
    @Test
    fun removingAFolderGivesBackWriteAccessToo() {
        val tree = grantedFolder(write = true)
        val controller = home()
        controller.swipeRow("Documents")

        answer(AlertDialog.BUTTON_POSITIVE)
        waitOutTheUndoBar()

        assertThat(persistedUris()).doesNotContain(tree.toString())
        assertThat(controller.rowTitles()).doesNotContain("Documents")
    }

    /** A file opened from the folder, as it sits in Recents (#82). */
    private fun recentInFolder(tree: android.net.Uri): android.net.Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, "f1").also { Recents.add(context, it, "zeta.docx") }

    /** The folder's files leave Recents with it, and adding the folder again does not bring them back. */
    @Test
    fun removingAFolderTakesItsFilesOutOfRecents() {
        val tree = grantedFolder()
        recentInFolder(tree)
        val controller = home()
        assertThat(controller.rowTitles()).contains("zeta.docx")

        controller.swipeRow("Documents")
        answer(AlertDialog.BUTTON_POSITIVE)

        // Gone with the folder's row while its Undo bar is up
        assertThat(controller.rowTitles()).containsNoneOf("zeta.docx", "Documents")
        waitOutTheUndoBar()
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertThat(Recents.all(context)).isEmpty()
    }

    @Test
    fun undoingAFoldersRemovalBringsItsFilesBackToRecents() {
        recentInFolder(grantedFolder())
        val controller = home()
        controller.swipeRow("Documents")
        answer(AlertDialog.BUTTON_POSITIVE)

        controller.undo()!!.performClick()
        shadowOf(context.mainLooper).idle()
        waitOutTheUndoBar()

        assertThat(controller.rowTitles()).containsAtLeast("zeta.docx", "Documents")
        assertThat(Recents.all(context).map { it.name }).containsExactly("zeta.docx")
    }

    /** A folder's file removed from Recents is still in its folder, so the question says so and the folder stays. */
    @Test
    fun removingAFolderFileFromRecentsKeepsTheFolder() {
        val tree = grantedFolder()
        val file = recentInFolder(tree)
        Recents.add(context, DocumentsContract.buildDocumentUriUsingTree(tree, "f2"), "alpha.docx")
        val controller = home()

        controller.swipeRow("zeta.docx")
        assertThat(latestDialog()!!.findViewById<TextView>(android.R.id.message)!!.text.toString())
            .isEqualTo(context.getString(R.string.remove_recent_in_folder_message, "zeta.docx"))
        answer(AlertDialog.BUTTON_POSITIVE)
        // Only that one waits on the Undo bar, not the folder's other files
        assertThat(controller.rowTitles()).contains("alpha.docx")
        assertThat(controller.rowTitles()).doesNotContain("zeta.docx")
        waitOutTheUndoBar()

        assertThat(Recents.all(context).map { it.name }).containsExactly("alpha.docx")
        assertThat(persistedUris()).contains(tree.toString())
        assertThat(controller.rowTitles()).contains("Documents")
    }

    @Test
    fun theDestructiveButtonDoesNotLookLikeTheDismissiveOne() {
        grantedFolder()
        val controller = home()
        controller.swipeRow("Documents")
        val dialog = latestDialog()!!

        val remove = dialog.getButton(AlertDialog.BUTTON_POSITIVE).currentTextColor
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE).currentTextColor
        assertThat(remove).isEqualTo(ContextCompat.getColor(context, R.color.gander_error))
        assertThat(cancel)
            .isEqualTo(ContextCompat.getColor(context, R.color.gander_on_surface_variant))
        assertThat(remove).isNotEqualTo(cancel)
    }

    // ---------------------------------------------------------------
    // About
    // ---------------------------------------------------------------

    /**
     * The About screen asks Android what the app requests and prints the
     * answer, rather than printing a claim. Under Robolectric the package
     * manager reports no requested permissions, so the answer shown is the
     * none line; the two update permissions themselves are pinned in
     * PrivacyManifestTest and by the build's merged-manifest gate.
     */
    @Test
    fun aboutReportsThePermissionsAndroidReports() {
        val controller = home()
        controller.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .menu.performIdentifierAction(R.id.action_about, 0)
        shadowOf(context.mainLooper).idle()

        val dialog = ShadowDialog.getLatestDialog()
        val text = dialog.findViewById<TextView>(R.id.aboutPermissions).text.toString()
        // Exactly the two the manual update check needs, read back from Android
        assertThat(text).isEqualTo("INTERNET\nREQUEST_INSTALL_PACKAGES")
    }

    /** About's File types row shows the shipped page as plain text, no renderer. */
    @Test
    fun theFileTypesRowShowsThePageAsText() {
        val controller = home()
        controller.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .menu.performIdentifierAction(R.id.action_about, 0)
        shadowOf(context.mainLooper).idle()

        val about = ShadowDialog.getLatestDialog()
        // The manual update check is offered, and only there.
        assertThat(about.findViewById<View>(R.id.aboutCheckUpdate).isShown).isTrue()
        about.findViewById<View>(R.id.aboutFileTypes).performClick()
        shadowOf(context.mainLooper).idle()

        val page = ShadowDialog.getLatestDialog()
        assertThat(page).isNotSameInstanceAs(about)
        val shipped = context.assets.open("file_types.md").use { it.readBytes().decodeToString() }
        val texts = mutableListOf<String>()
        fun collect(view: View) {
            if (view is TextView) texts += view.text.toString()
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        collect(page.window!!.decorView)
        assertThat(texts).contains(shipped)
        // Nothing was handed to the viewer: no Markdown renderer in this fork.
        assertThat(shadowOf(controller.get()).nextStartedActivity).isNull()
    }

    @Test
    fun menuShowsHomeOptionsAtHomeAndFolderOptionsInFolder() {
        grantedFolder()
        val controller = home()
        val toolbar = controller.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)

        assertThat(toolbar.menu.findItem(R.id.action_share_app).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_about).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_sort).isVisible).isFalse()
        assertThat(toolbar.menu.findItem(R.id.action_filter).isVisible).isFalse()

        controller.clickRow("Documents")

        assertThat(toolbar.menu.findItem(R.id.action_sort).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_filter).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_share_app).isVisible).isFalse()
        assertThat(toolbar.menu.findItem(R.id.action_about).isVisible).isFalse()

        controller.get().onBackPressedDispatcher.onBackPressed()
        shadowOf(context.mainLooper).idle()

        assertThat(toolbar.menu.findItem(R.id.action_share_app).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_about).isVisible).isTrue()
        assertThat(toolbar.menu.findItem(R.id.action_sort).isVisible).isFalse()
        assertThat(toolbar.menu.findItem(R.id.action_filter).isVisible).isFalse()
    }

    @Test
    fun sortDialogChangesSortAndPersists() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")

        val toolbar = controller.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        toolbar.menu.performIdentifierAction(R.id.action_sort, 0)
        shadowOf(context.mainLooper).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        val which = Settings.SortOrder.LARGEST.ordinal
        dialog.listView.performItemClick(null, which, which.toLong())
        shadowOf(context.mainLooper).idle()

        assertThat(Settings.sortOrder(context)).isEqualTo(Settings.SortOrder.LARGEST)

        // Zeta (2048) comes before alpha (1024) when sorted by size descending
        val titles = controller.rowTitles()
        assertThat(titles).containsAtLeast("zeta.docx", "alpha.docx").inOrder()
    }

    @Test
    fun filterDialogFiltersFilesShowsSubtitleAndClearsOnHome() {
        FakeDocumentsProvider.install()
            .folder(
                "root", "Documents",
                ChildDoc("f1", "doc1.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 1024, 0),
                ChildDoc("f2", "slides.pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", 512, 0),
                ChildDoc("f3", "sheet.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 2048, 0),
            )
        val tree = FakeDocumentsProvider.treeUri()
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val controller = home()
        controller.clickRow("Documents")

        assertThat(controller.rowTitles()).containsAtLeast("doc1.docx", "slides.pptx", "sheet.xlsx")

        val toolbar = controller.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        toolbar.menu.performIdentifierAction(R.id.action_filter, 0)
        shadowOf(context.mainLooper).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val container = dialog.findViewById<ViewGroup>(R.id.filterItemsContainer)!!

        for (i in 0 until container.childCount) {
            val row = container.getChildAt(i)
            val badge = row.findViewById<TextView>(R.id.filterBadge)
            if (badge.text == "DOC") {
                row.performClick()
            }
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(context.mainLooper).idle()

        assertThat(controller.rowTitles()).contains("doc1.docx")
        assertThat(controller.rowTitles()).doesNotContain("slides.pptx")
        assertThat(controller.rowTitles()).doesNotContain("sheet.xlsx")
        assertThat(toolbar.subtitle?.toString()).isEqualTo("Filtered: DOC")

        // Going back to home screen clears the filter and subtitle
        controller.get().onBackPressedDispatcher.onBackPressed()
        shadowOf(context.mainLooper).idle()

        assertThat(toolbar.subtitle).isNull()

        // Re-entering folder has filter cleared
        controller.clickRow("Documents")
        assertThat(toolbar.subtitle).isNull()
        assertThat(controller.rowTitles()).containsAtLeast("doc1.docx", "slides.pptx", "sheet.xlsx")

        // Set filter again and test saving instance state across rotation
        toolbar.menu.performIdentifierAction(R.id.action_filter, 0)
        shadowOf(context.mainLooper).idle()
        val dialog2 = ShadowDialog.getLatestDialog() as AlertDialog
        val container2 = dialog2.findViewById<ViewGroup>(R.id.filterItemsContainer)!!
        container2.getChildAt(0).performClick()
        dialog2.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(context.mainLooper).idle()

        val state = Bundle()
        controller.saveInstanceState(state)
        assertThat(state.getStringArrayList("active_filters")).containsExactly("DOC")

        val second = home(state)
        val secondToolbar = second.get().findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        assertThat(secondToolbar.subtitle?.toString()).isEqualTo("Filtered: DOC")
        assertThat(second.rowTitles()).contains("doc1.docx")
        assertThat(second.rowTitles()).doesNotContain("slides.pptx")
        assertThat(second.rowTitles()).doesNotContain("sheet.xlsx")
    }

    // ---------------------------------------------------------------
    // Searching a folder by name (#80)
    // ---------------------------------------------------------------

    private fun ActivityController<MainActivity>.searchBar(): View = get().findViewById(R.id.folderSearchBar)

    private fun ActivityController<MainActivity>.searchBox(): android.widget.EditText =
        get().findViewById(R.id.folderSearchInput)

    private fun ActivityController<MainActivity>.search(typed: String) {
        bar().menu.performIdentifierAction(R.id.action_search, 0)
        searchBox().setText(typed)
        shadowOf(context.mainLooper).idle()
    }

    @Test
    fun searchNarrowsAFoldersRowsByNameAndReadsTheFolderOnce() {
        val books = FakeDocumentsProvider.install()
            .folder(
                "root", "Books",
                ChildDoc("d1", "Tolstoy", MIME_DIR, 0, 0),
                ChildDoc("d2", "Pushkin", MIME_DIR, 0, 0),
                ChildDoc("f1", "Tolstoy - War and Peace (1869).docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 0),
                ChildDoc("f2", "Chekhov - Stories.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 10, 0),
                ChildDoc("f3", "Résumé.pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", 10, 0),
            )
        context.contentResolver.takePersistableUriPermission(
            FakeDocumentsProvider.treeUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val controller = home()
        assertThat(controller.bar().menu.findItem(R.id.action_search).isVisible).isFalse()
        controller.clickRow("Books")
        assertThat(controller.bar().menu.findItem(R.id.action_search).isVisible).isTrue()
        assertThat(controller.searchBar().visibility).isEqualTo(View.GONE)
        val reads = books.childReads

        controller.search("tols")

        // Folders and files alike, and the button gives way to the bar it opened
        assertThat(controller.rowTitles()).containsExactly("Tolstoy", "Tolstoy - War and Peace (1869).docx").inOrder()
        assertThat(controller.searchBar().visibility).isEqualTo(View.VISIBLE)
        assertThat(controller.bar().menu.findItem(R.id.action_search).isVisible).isFalse()
        controller.searchBox().setText("resume")
        shadowOf(context.mainLooper).idle()
        assertThat(controller.rowTitles()).containsExactly("Résumé.pptx")
        // Each letter narrows what was read, rather than asking the provider again
        assertThat(books.childReads).isEqualTo(reads)

        controller.searchBox().setText("dostoevsky")
        shadowOf(context.mainLooper).idle()
        val rv = controller.list()
        val adapter = rv.adapter!!
        assertThat(adapter.itemCount).isEqualTo(1)
        val holder = adapter.createViewHolder(rv, adapter.getItemViewType(0))
        adapter.bindViewHolder(holder, 0)
        assertThat(holder.itemView.findViewById<TextView>(R.id.hintText)?.text?.toString())
            .isEqualTo(context.getString(R.string.search_empty, "dostoevsky"))
    }

    /** A fresh read overtaken by a letter typed is done by the letter's render, not dropped. */
    @Test
    fun aLetterTypedBeforeAFreshReadDrawsReadsTheFolderAgain() {
        val books = FakeDocumentsProvider.install()
            .folder("root", "Books", ChildDoc("f1", "old notes.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 0))
        context.contentResolver.takePersistableUriPermission(
            FakeDocumentsProvider.treeUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val held = ArrayDeque<Runnable>()
        var holding = false
        val controller = home()
        controller.get().loader = directExecutor { if (holding) held += it else it.run() }
        controller.clickRow("Books")
        // A file arrives while a document is open, and the reader types as soon as they are back
        books.folder(
            "root", "Books",
            ChildDoc("f1", "old notes.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 0),
            ChildDoc("f2", "new notes.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 0),
        )
        holding = true
        controller.pause().resume()
        controller.search("notes")
        holding = false
        while (held.isNotEmpty()) held.removeFirst().run()
        shadowOf(context.mainLooper).idle()

        assertThat(controller.rowTitles()).containsExactly("new notes.docx", "old notes.docx").inOrder()
    }

    @Test
    fun backClosesTheSearchBeforeLeavingTheFolder() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")
        controller.search("zeta")
        assertThat(controller.rowTitles()).containsExactly("zeta.docx")

        controller.get().onBackPressedDispatcher.onBackPressed()
        shadowOf(context.mainLooper).idle()

        assertThat(controller.barTitle()).isEqualTo("Documents")
        assertThat(controller.searchBar().visibility).isEqualTo(View.GONE)
        assertThat(controller.searchBox().text.toString()).isEmpty()
        assertThat(controller.rowTitles()).containsExactly("Leases", "alpha.docx", "zeta.docx").inOrder()
        assertThat(controller.bar().menu.findItem(R.id.action_search).isVisible).isTrue()

        controller.get().onBackPressedDispatcher.onBackPressed()
        shadowOf(context.mainLooper).idle()
        assertThat(controller.list().visibility).isEqualTo(View.VISIBLE)
        assertThat(controller.bar().menu.findItem(R.id.action_search).isVisible).isFalse()
    }

    @Test
    fun goingIntoAFolderLeavesTheSearchBehind() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")
        controller.search("lea")
        controller.clickRow("Leases")

        assertThat(controller.barTitle()).isEqualTo("Leases")
        assertThat(controller.searchBar().visibility).isEqualTo(View.GONE)
        assertThat(controller.searchBox().text.toString()).isEmpty()
    }

    @Test
    fun aSearchSurvivesARotation() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")
        controller.search("alp")

        val state = Bundle()
        controller.saveInstanceState(state)
        val second = home(state)

        assertThat(second.searchBar().visibility).isEqualTo(View.VISIBLE)
        assertThat(second.searchBox().text.toString()).isEqualTo("alp")
        assertThat(second.rowTitles()).containsExactly("alpha.docx")
    }

    private fun ActivityController<MainActivity>.bar(): MaterialToolbar = get().findViewById(R.id.toolbar)

    private fun ActivityController<MainActivity>.barTitle(): String = bar().title.toString()

    /** The row titled [title], bound as the list would draw it now. */
    private fun ActivityController<MainActivity>.boundRow(title: String): View {
        val rv = list()
        val adapter = rv.adapter!!
        return (0 until adapter.itemCount).firstNotNullOf { position ->
            val holder = adapter.createViewHolder(rv, adapter.getItemViewType(position))
            adapter.bindViewHolder(holder, position)
            holder.itemView.takeIf { it.findViewById<TextView>(R.id.title)?.text?.toString() == title }
        }
    }

    /** Holds the row titled [title] down, and answers whether the row took it. */
    private fun ActivityController<MainActivity>.holdRow(title: String): Boolean {
        val row = boundRow(title)
        return (row.isLongClickable && row.performLongClick()).also { shadowOf(context.mainLooper).idle() }
    }

    /** A folder's badge is a folder, not the letters "DIR", and TalkBack says "folder" after its name. */
    @Test
    fun aFolderRowShowsAndSaysFolder() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")
        val leases = controller.boundRow("Leases")
        val badge = leases.findViewById<TextView>(R.id.badge)
        assertThat(badge.text.toString()).isEmpty()
        assertThat(shadowOf(badge.foreground).createdFromResId).isEqualTo(R.drawable.ic_badge_folder)
        assertThat(leases.contentDescription.toString()).isEqualTo("Leases, folder")
        // A file's badge is still its letters, and recycled rows lose the folder
        val alpha = controller.boundRow("alpha.docx")
        assertThat(alpha.findViewById<TextView>(R.id.badge).foreground).isNull()
        assertThat(alpha.contentDescription.toString()).startsWith("alpha.docx, DOC")
    }

    /** Holding a folder file down picks nothing: there is no photo picking in this fork. */
    @Test
    fun holdingAFolderFileStartsNothing() {
        grantedFolder()
        val controller = home()
        controller.clickRow("Documents")
        assertThat(controller.holdRow("alpha.docx")).isFalse()
        assertThat(controller.barTitle()).isEqualTo("Documents")
        assertThat(shadowOf(controller.get()).nextStartedActivity).isNull()
    }

    /** A folder lists its Office files and subfolders only; anything else is not listed. */
    @Test
    fun aFolderListsOnlyOfficeFiles() {
        FakeDocumentsProvider.install().folder(
            "root", "Mixed",
            ChildDoc("d1", "Sub", MIME_DIR, 0, 0),
            ChildDoc("f1", "report.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 10, 0),
            ChildDoc("f2", "photo.jpg", "image/jpeg", 10, 0),
            ChildDoc("f3", "paper.pdf", "application/pdf", 10, 0),
            ChildDoc("f4", "notes.txt", "text/plain", 10, 0),
        )
        context.contentResolver.takePersistableUriPermission(
            FakeDocumentsProvider.treeUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val controller = home()
        controller.clickRow("Mixed")
        assertThat(controller.rowTitles()).containsExactly("Sub", "report.docx").inOrder()
    }
}
