package com.arjun.gander

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.print.PrintManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import com.arjun.gander.FileKind.Companion.detect
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import java.util.concurrent.Executors

open class ViewerActivity : AppCompatActivity() {

    companion object {
        /** What goes from the menu when the page says its document could not be shown, or its renderer goes. */
        private val DOCUMENT_ONLY_ACTIONS = listOf(
            R.id.action_search, R.id.action_night_mode, R.id.action_print,
            R.id.action_go_to_page, R.id.action_contents,
        )

        const val EXTRA_PATH = "path"

        /** The document id of the folder Gander listed the file in, for where its provider can't say. */
        const val EXTRA_FOLDER = "folder"

        /**
         * The one part of the cache Gander's FileProvider covers: the files of its own the viewer
         * can share, which are text another app shared and About's pages.
         */
        fun shareableDir(context: Context): File = File(context.cacheDir, "shared").apply { mkdirs() }

        private const val STATE_COPY_SOURCE = "copy_source"

        /** The keys a WebView scrolls a document by. */
        private val SCROLL_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END,
        )

        /**
         * This activity again, under the name Gander's own screens open it by.
         *
         * A subclass, InternalViewer, so that it can be declared not exported and nothing outside
         * Gander can start it, which lets the activity tell a file Gander chose from one another app
         * handed it. The exported name is the door for other apps, and through it only a
         * content URI from someone else's provider comes in, the grant that came with it
         * being the whole of what Gander may read. Gander's own URIs and paths are refused
         * there, because each reads with Gander's access rather than the sender's:
         * - a file:// path or the path extra, anything Gander's own storage holds, such as
         *   the Recents file, or /dev/zero, which never ends;
         * - its FileProvider, which covers the cache.
         * And only a file opened from Gander's own screens goes into Recents, so another app
         * cannot plant an entry there under a name of its choosing.
         *
         * Documents never leave the phone: the only network use in the app is the manual
         * update check in About, which no document can reach. Another app has no business
         * deciding what Gander shows either way.
         */
        const val INTERNAL_VIEWER = "com.arjun.gander.InternalViewer"
    }

    private var webView: ScrollProbeWebView? = null

    /** The scroll thumb beside every WebView page but a picture's. See [FastScroll]. */
    private val fastScroll: FastScroll by lazy {
        FastScroll(
            this, { webView },
            grabbed = {
                documentChrome?.grabbed()
                channel.tell(PortCommand.moved())
            },
            released = { event ->
                documentChrome?.touched(event)
                readout.restartIdle()
            },
            dragReadout = { readout.dragged(it) },
        )
    }

    /**
     * Whether the page on show searches its own text over the channel, see [searchesInPage],
     * rather than being searched by Chromium's own find. Decided once the WebView exists.
     */
    private var pageSearches = false

    /**
     * Whether the page on show is the card saying the WebView is too old for the file's format,
     * see [webViewFloorParams], which has no document on it to search, size, turn over or print.
     * Decided once the WebView exists, since each answer asks the package manager.
     */
    private var underFloorCard = false

    /** The file the destination picker is currently open for. */
    private var copySource: Uri? = null

    /** The box offering a tapped link's address, while it is up: see [offerAddress]. */
    private var linkOffer: AlertDialog? = null

    /** Whether the page has put up its card saying the document could not be shown. */
    private var documentFailed = false

    /** The prose page drew a presentation as an outline, whose note offers Open in another app. */
    private var outlineShown = false

    /** Hands the file on show to another app, for that card's button. */
    private var openElsewhere: (() -> Unit)? = null

    /** The title bar over a document, which goes up out of sight as it is read. See [DocumentChrome]. Read by tests. */
    internal var documentChrome: DocumentChrome? = null
        private set

    /** The double tap of a document's pages or a picture in the WebView. See [DoubleTapZoom]. */
    private var doubleTapZoom: DoubleTapZoom? = null

    private val createDocument = CreateTypedDocument()

    /** Writes the open file wherever the reader points the picker. See [SaveCopy]. */
    @androidx.annotation.VisibleForTesting
    internal val copier by lazy { SaveCopy(this) }

    private val saveCopy = registerForActivityResult(createDocument) { dest ->
        val src = copySource
        copySource = null
        if (dest != null && src != null) copier.copy(src, dest)
    }

    /**
     * The picker outlives the activity if Android reclaims the process while it is
     * open, and the callback is handed the destination but never the source, so
     * without this the save comes back to a null source and silently does nothing.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_COPY_SOURCE, copySource?.toString())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        padForBarsAndKeyboard(findViewById(R.id.root))
        onBackPressedDispatcher.addCallback(this, search.backCallback)
        // After the search bar's, so it is asked first: what it closes is over the whole page
        onBackPressedDispatcher.addCallback(this, coverBackCallback)
        readout.indicator.setOnClickListener { readout.askForPage() }

        copySource = savedInstanceState?.getString(STATE_COPY_SOURCE)?.let(Uri::parse)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        val container = findViewById<FrameLayout>(R.id.container)

        // Files arrive via VIEW (data), the share sheet (EXTRA_STREAM), or a plain path
        // extra from Gander itself. Who sent them decides which of those may be opened:
        // see INTERNAL_VIEWER.
        val fromGander = componentName.className == INTERNAL_VIEWER
        val handed = intent.data
            ?: IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: intent.getStringExtra(EXTRA_PATH)?.let { Uri.fromFile(File(it)) }
        if (handed != null && !fromGander && !mayOpenFromOutside(handed)) {
            finish()
            return
        }
        val uri = handed
        if (uri == null) {
            finish()
            return
        }

        val name = resolveDisplayName(uri)
        toolbar.title = name
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull() ?: intent.type

        // Picker selections carry a persistable grant, and a file in an added folder is kept
        // open by the folder's; both go in Recents. Anything else throws here and is skipped.
        // Only from Gander's own screens: another app offering a persistable grant would
        // otherwise get an entry, under a name of its choosing.
        if (fromGander && uri.scheme == "content") {
            runCatching {
                if (!Recents.inAddedFolder(this, uri)) {
                    contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                Recents.add(this, uri, name)
            }
        }

        fun show(kind: FileKind) {
            showWeb(container, uri, kind, name, ext)
            search.setUp(toolbar, kind, pageSearches, underFloorCard)
            setUpActions(toolbar, kind, uri, name, ext, mime)
            if (fromGander) findNeighbours(toolbar, uri, kind)
            // A document that opens turned over opens with the parts around it dark as well
            if (loadedNight) nightChrome.show(true)
        }

        val detected = detect(ext, mime)
        // A file for the prose page may be Word's single-file XML, which only the Word page
        // reads, whatever it is named or typed as, or a .pptx under the old name. See
        // wordFileOpensAs.
        if (detected == FileKind.PROSE) {
            return offMain(::show) { app ->
                runCatching {
                    app.contentResolver.openInputStream(uri)?.use { wordFileOpensAs(it, ext) }
                }.getOrNull() ?: detected
            }
        }
        // Anything that is not Word, Excel or PowerPoint gets the unsupported card,
        // which offers to hand the file to another app.
        show(detected)
    }

    /**
     * A tapped link to a website, an email address or a phone number, issue #91: the whole
     * address, with Open, Copy and Cancel. Open hands it to the browser, mail app or dialer,
     * which comes to the front, so nothing in a document leaves the phone unseen. The address is
     * shown in full rather than the link's text, which is how a link that says one site and
     * leads to another gives itself away.
     */
    private fun offerAddress(address: Uri) {
        if (!inFront() || linkOffer?.isShowing == true) return
        val text = address.toString()
        linkOffer = DialogBuilder(nightChrome.dialogs)
            .setTitle(R.string.open_link_title)
            .setMessage(text)
            .setPositiveButton(R.string.open_link) { _, _ -> openAddress(address) }
            .setNeutralButton(R.string.copy_address) { _, _ -> copyAddress(text) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openAddress(address: Uri) {
        val view = Intent(Intent.ACTION_VIEW, address).addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching { startActivity(view) }
            .onFailure { Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show() }
    }

    private fun copyAddress(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.link_address), text))
        // From Android 13 the phone shows what was copied by itself
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.address_copied, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Asks [ask] off the main thread and hands its answer to [then] on it, unless the viewer has
     * gone by then.
     */
    private fun <T> offMain(then: (T) -> Unit, ask: (Context) -> T) {
        val app = applicationContext
        val main = Handler(Looper.getMainLooper())
        val worker = documentLoader ?: Executors.newSingleThreadExecutor()
        worker.execute {
            val answer = ask(app)
            main.post { if (!isDestroyed) then(answer) }
        }
        (worker as? java.util.concurrent.ExecutorService)?.shutdown()
    }

    /**
     * The title bar's actions: Night mode, Go to page, Contents, Print, Share, Save a
     * copy and Show in file manager.
     */
    private fun setUpActions(
        toolbar: MaterialToolbar,
        kind: FileKind,
        uri: Uri,
        name: String,
        ext: String,
        mime: String?
    ) {
        setUpNightMode(toolbar, kind)
        readout.goToPageItem = toolbar.menu.findItem(R.id.action_go_to_page).apply {
            setOnMenuItemClickListener { readout.askForPage(); true }
        }
        readout.contentsItem = toolbar.menu.findItem(R.id.action_contents).apply {
            // A Word document's headings, which its page sent: see ContentsList
            setOnMenuItemClickListener { readout.showContentsList(); true }
        }
        setUpPrint(toolbar, kind, name)
        pointActionsAt(toolbar, uri, name, ext, mime)
    }

    /** Share, Save a copy and Show in file manager, for the file on show. */
    private fun pointActionsAt(toolbar: MaterialToolbar, uri: Uri, name: String, ext: String, mime: String?) {
        toolbar.menu.findItem(R.id.action_share).setOnMenuItemClickListener {
            shareFile(uri, ext, mime)
            true
        }
        openElsewhere = { openInAnotherApp(uri, ext, mime) }
        toolbar.menu.findItem(R.id.action_save_copy).setOnMenuItemClickListener {
            copySource = uri
            createDocument.type = mime
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "*/*"
            // No picker on the device is the only way this throws, and it leaves
            // the reader on the document rather than on a crash
            runCatching { saveCopy.launch(name) }.onFailure {
                copySource = null
                Toast.makeText(this, R.string.save_copy_failed, Toast.LENGTH_SHORT).show()
            }
            true
        }

        val folder = containingFolder(uri)
        toolbar.menu.findItem(R.id.action_open_folder).apply {
            isVisible = folder != null
            setOnMenuItemClickListener {
                openFolder(folder ?: return@setOnMenuItemClickListener true)
                true
            }
        }
    }

    private fun inFront() = !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    /**
     * Turning a document's pages over for reading in the dark: a Word document's, a
     * legacy .doc or .ppt's on the prose page, and a spreadsheet's.
     *
     * Only where the page is handed the message port, see [PageChannel.handedTo], since that is the
     * whole of how it is told. Without it a document still opens in the right mode from the
     * URL, but a control that could not change it would quietly do nothing.
     */
    private fun setUpNightMode(toolbar: MaterialToolbar, kind: FileKind) {
        val item = toolbar.menu.findItem(R.id.action_night_mode)
        // Not for a card in place of the document, saying the WebView is too old or isn't there:
        // turning a card dark is not a feature
        val blocked = webView == null || underFloorCard
        if (!kind.turnsOver || !PageChannel.handedTo(kind, pageSearches) || blocked) {
            item.isVisible = false
            return
        }
        item.isVisible = true
        item.isChecked = Settings.night(this)
        item.setOnMenuItemClickListener {
            val on = !it.isChecked
            it.isChecked = on
            Settings.setNight(this, on)
            nightChrome.show(on)
            if (channel.isOpen) loadedNight = on
            channel.tell(PortCommand.nightMode(on))
            true
        }
    }

    /** Print, through Android's own print screen. Issue #45. */
    private fun setUpPrint(toolbar: MaterialToolbar, kind: FileKind, name: String) {
        val item = toolbar.menu.findItem(R.id.action_print)
        val route = printRoute(kind)
        // A card saying the WebView is too old or isn't there has no document on it to print
        val blocked = webView == null || underFloorCard
        if (route == null || blocked || !packageManager.hasSystemFeature(PackageManager.FEATURE_PRINTING)) {
            item.isVisible = false
            return
        }
        item.isVisible = true
        item.setOnMenuItemClickListener {
            print(name)
            true
        }
    }

    private fun print(name: String) {
        val job = printJobName(name)
        val adapter = webView?.createPrintDocumentAdapter(job)
        val started = adapter != null && runCatching {
            checkNotNull(getSystemService(PrintManager::class.java)).print(job, adapter, null)
        }.isSuccess
        if (!started) Toast.makeText(this, R.string.print_failed, Toast.LENGTH_SHORT).show()
    }

    /**
     * Next file and Previous file, once the folder has been read, for a file from a folder added
     * in Gander. Greyed at either end of the folder. Nothing is offered for a file alone
     * in its folder, or one another app opened, which comes without its folder.
     */
    private fun findNeighbours(toolbar: MaterialToolbar, uri: Uri, kind: FileKind) {
        if (!DocumentsContract.isTreeUri(uri)) return
        val openedIn = intent.getStringExtra(EXTRA_FOLDER)
        offMain({ found: Neighbours? ->
            if (found == null || !found.any) return@offMain
            val back = found.previous?.let { doc -> { stepTo(uri, doc, forward = false) } }
            val on = found.next?.let { doc -> { stepTo(uri, doc, forward = true) } }
            for ((id, go) in listOf(R.id.action_next_file to on, R.id.action_previous_file to back)) {
                toolbar.menu.findItem(id)?.apply {
                    isVisible = true
                    isEnabled = go != null
                    setOnMenuItemClickListener {
                        go?.invoke()
                        true
                    }
                }
            }
        }) { app -> neighboursOf(app.contentResolver, uri, Settings.sortOrder(app), openedIn) }
    }

    /**
     * Opens [to], from the same folder as [from], in a viewer of its own in place of this one, so it
     * is read, routed and filed in Recents as any file opened from the folder is, and Back still
     * goes to the folder. It slides in from the side it lies on.
     */
    private fun stepTo(from: Uri, to: ChildDoc, forward: Boolean) {
        // A second tap lands before this viewer has gone, and would open a second one over the first
        if (isFinishing) return
        val target = runCatching { DocumentsContract.buildDocumentUriUsingTree(from, to.docId) }.getOrNull() ?: return
        startActivity(
            Intent()
                .setClassName(this, INTERNAL_VIEWER)
                .setData(target)
                .putExtra(EXTRA_FOLDER, intent.getStringExtra(EXTRA_FOLDER))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        finish()
        // Still honoured for the start and finish just made. Its replacement, overrideActivityTransition,
        // is set by the viewer being opened, which would then have to be told which way it came from.
        @Suppress("DEPRECATION")
        overridePendingTransition(
            if (forward) R.anim.file_next_in else R.anim.file_previous_in,
            if (forward) R.anim.file_next_out else R.anim.file_previous_out,
        )
    }

    /**
     * What the page's card says the document could not be shown: Search, Night mode, Print, Go to
     * page and Contents go, as they do when the renderer goes, since each would act on a
     * document that is not there. Share, Save a copy and Show in file manager stay, as the file
     * itself is still there to hand on.
     */
    private fun onDocumentFailed() {
        if (documentFailed) return
        documentFailed = true
        search.close()
        takeDocumentControls()
    }

    /** Takes away the menu's document-only items, the page readout and the scroll thumb. */
    private fun takeDocumentControls() {
        val menu = findViewById<MaterialToolbar>(R.id.toolbar).menu
        for (id in DOCUMENT_ONLY_ACTIONS) menu.findItem(id)?.isVisible = false
        readout.pageAt = 0
        readout.pageTotal = 0
        readout.fader.hideNow()
        fastScroll.turnOff()
    }

    /**
     * Offers the file to the apps that open its type, for a file Gander could not show. Not to
     * Gander itself, for the reason Share gives.
     */
    private fun openInAnotherApp(uri: Uri, ext: String, mime: String?) {
        val outUri = outgoingUri(uri)
        if (outUri == null) {
            Toast.makeText(this, R.string.open_elsewhere_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(outUri, mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(view, getString(R.string.open_elsewhere))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }
            .onFailure { Toast.makeText(this, R.string.open_elsewhere_failed, Toast.LENGTH_SHORT).show() }
    }

    /**
     * [uri] as another app is handed it. Received content:// URIs go out with a read grant passed
     * along; our own file:// URIs (the shared-text temp file) go through the FileProvider.
     */
    private fun outgoingUri(uri: Uri): Uri? =
        if (uri.scheme == "content") uri
        else runCatching {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", File(uri.path!!))
        }.getOrNull()

    private fun shareFile(uri: Uri, ext: String, mime: String?) {
        val shareUri = outgoingUri(uri)
        if (shareUri == null) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*")
            .putExtra(Intent.EXTRA_STREAM, shareUri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Not to Gander itself, as the home screen's share is not: the file is already
        // open right here.
        val chooser = Intent.createChooser(send, getString(R.string.share_file))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        // Some Android versions refuse to delegate a tree-derived grant and
        // throw here rather than at read time
        runCatching { startActivity(chooser) }
            .onFailure { Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show() }
    }

    /**
     * The folder this document is in, for the Files app, or null where its provider has no place
     * on the phone's storage, which hides the menu item. The MediaStore lookup is here because it
     * needs a resolver; the rest is provider id string work in StorageUris.kt.
     */
    private fun containingFolder(uri: Uri): Uri? = parentDocUri(
        uri,
        Environment.getExternalStorageDirectory().absolutePath
    ) { mediaUri ->
        contentResolver.query(mediaUri, arrayOf("_data"), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun openFolder(folder: Uri) {
        // The system Files app (and most file managers) handle VIEW on a
        // directory document; no grant needed, they have provider access
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR)
        runCatching { startActivity(view) }.onFailure {
            Toast.makeText(this, R.string.no_file_manager, Toast.LENGTH_SHORT).show()
        }
    }

    /** Gander's own end of the channel to the page, for every page that is given one. */
    private val channel = PageChannel()

    /** Search in the page on show. See [InPageSearch]. */
    private val search: InPageSearch by lazy {
        InPageSearch(
            this, channel, { webView },
            opened = {
                documentChrome?.searching(true)
                readout.fader.hideNow()
            },
            closed = { documentChrome?.searching(false) },
        )
    }

    /**
     * The night mode the page was loaded with, so a tap made before the channel exists
     * is not lost. setUpNightMode runs in onCreate and the port only arrives on page
     * finished; in between the item is tappable and there is nowhere to send it. The
     * preference is the truth, so the port corrects the page on the way up, the same
     * way openChannel replays a query typed too early.
     */
    private var loadedNight = false

    /**
     * Back while a sheet has a cell selected, whose bar Back puts away before it leaves.
     * The page says when there is: see [PortMessage.Covered].
     *
     * Switched off as it fires rather than on the page's word that the thing has closed, so
     * a page that never answers cannot hold on to Back.
     */
    private val coverBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            isEnabled = false
            channel.tell(PortCommand.closeOver())
        }
    }

    /**
     * Where a document's length is looked up before the page loads, which means asking
     * its provider. Tests swap in one that runs inline.
     */
    @androidx.annotation.VisibleForTesting
    internal var documentLoader: java.util.concurrent.Executor? = null

    /** The viewer's own parts, dark with a document in night mode. See [NightChrome]. */
    private val nightChrome by lazy { NightChrome(this) }

    /** Where in the document the reader is, and the page or place kept. See [PageReadout]. */
    @androidx.annotation.VisibleForTesting
    internal val readout: PageReadout by lazy {
        PageReadout(
            this, nightChrome, channel, { webView },
            searchOpen = { search.isOpen },
            dragging = { fastScroll.dragging },
            touchExploration = ::touchExplorationOn,
        )
    }

    private val accessibility: AccessibilityManager? by lazy {
        getSystemService(ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }

    private fun touchExplorationOn(): Boolean =
        accessibility?.isTouchExplorationEnabled == true

    /**
     * Hands the page its end of the channel, see [PageChannel], and sends down it what was
     * asked for before it existed.
     */
    private fun openChannel(web: WebView, kind: FileKind) {
        if (!channel.open(web) { said -> heard(said, kind) }) return
        // Anything typed while there was nowhere to send it.
        if (search.pendingQuery.isNotEmpty()) channel.tell(PortCommand.query(search.pendingQuery))
        // And any night mode tapped in the same window. Compared against what the URL
        // carried rather than tracked as a flag, so any number of taps comes out right.
        if (Settings.night(this) != loadedNight) {
            loadedNight = Settings.night(this)
            channel.tell(PortCommand.nightMode(loadedNight))
        }
        // And the title bar as it is now, which may not be as the URL had it
        documentChrome?.replay()
    }

    /** What the page on show, a [kind], said over the channel. */
    private fun heard(said: PortMessage?, kind: FileKind) {
        when (said) {
            // Only a document that counts pages has pages to report. Any other
            // page saying so is its document talking, and is not given a
            // readout to write in.
            is PortMessage.Page -> if (kind.paged) {
                if (readout.pageTotal == 0) readout.goToPageItem?.isVisible = true
                readout.pageAt = said.n
                readout.pageTotal = said.of
                readout.showContentsItem()
                readout.setText()
                readout.show()
            }
            is PortMessage.SearchCount ->
                search.counted(said.at, said.total, said.done)
            // Where in a document that counts no pages the reader is
            is PortMessage.Place -> if (readout.spotKept) {
                readout.docPlace = Positions.Place(said.chapter, said.past)
                // The page works its place out once it has stopped moving, and
                // that may be after the viewer has left the screen and saved
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    readout.save()
                }
            }
            // A sheet's selected cell
            is PortMessage.Covered ->
                if (kind == FileKind.XLSX) coverBackCallback.isEnabled = said.on
            // A Word document's headings
            is PortMessage.Contents -> if (kind == FileKind.DOCX) {
                readout.listedContents = said.entries
                readout.showContentsItem()
            }
            PortMessage.Failed -> onDocumentFailed()
            // The outline of a PowerPoint 97-2003 file has the button too. The prose page runs no
            // script of the file's, so only Gander's own code there can have said "outline"
            PortMessage.Outline -> if (kind == FileKind.PROSE) outlineShown = true
            // Only once the card or the outline that has the button is up
            PortMessage.OpenElsewhere -> if (documentFailed || outlineShown) openElsewhere?.invoke()
            // Anything else came from the document rather than from
            // the renderer, and is dropped without a word.
            null -> Unit
        }
    }

    private fun closeChannel() {
        channel.close()
        search.forgetCount()
    }

    private fun mayOpenFromOutside(uri: Uri): Boolean {
        val authority = uri.authority?.substringAfterLast('@') ?: return false
        return uri.scheme == "content" &&
            !authority.equals(packageName, ignoreCase = true) &&
            !authority.startsWith("$packageName.", ignoreCase = true)
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        cursor.getString(idx)?.let { return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun showWeb(container: FrameLayout, uri: Uri, kind: FileKind, name: String, ext: String) {
        // Android throws here when it has no working WebView: while Android System WebView is
        // being updated, or where someone has turned it off
        val web = runCatching { ScrollProbeWebView(this) }.getOrElse {
            showCard(container, R.string.no_webview, R.string.no_webview_detail)
            return
        }
        webView = web
        pageSearches = searchesInPage(kind, webViewChromiumMajor(web.settings.userAgentString))

        with(web.settings) {
            javaScriptEnabled = true
            // Off, which is also the default, and said here so it stays off. Nothing
            // Gander ships reads or writes it, and on a page that renders an untrusted
            // document it is only a place for script that should never have run to leave
            // something behind for the next document to find.
            domStorageEnabled = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            // Explicitly off, not merely by platform default: a file: page must never
            // reach other files, and no origin may read another's. Gander Office holds
            // the INTERNET permission for its manual update check, so the document
            // sandbox is stated in full here rather than inherited.
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            /*
             * WebView's own floor on rendered text, which is 8 and is not neutral for a
             * sheet: it measures text on a canvas, which no floor reaches, to tell what
             * fits a cell, and 5 point text drawn at the floor's 8 px came out a fifth
             * wider than measured, spilling where Excel's fits. Its zoom is CSS zoom,
             * which the floor leaves alone.
             */
            if (kind == FileKind.XLSX) minimumFontSize = 1
            readout.phoneTextZoom = textZoom
            // A sheet takes the phone's text size as the zoom it opens at, cells and all, rather
            // than as larger letters in columns the file sized for smaller ones: see the URL below
            if (kind == FileKind.XLSX) textZoom = 100
        }
        readout.spotKept = kind.keepsSpot

        // Cookies go for the same reason as DOM storage. Nothing here ever sets one, since
        // every response comes from this app, so the jar could only hold what a document's
        // own script put there.
        CookieManager.getInstance().apply {
            setAcceptCookie(false)
            setAcceptThirdPartyCookies(web, false)
        }

        // Neither of these can change while the document is open, and a ranged load
        // asks for hundreds of pieces, so they are resolved once rather than per request:
        // the type here, and the length before the page loads, below, since that is a
        // round trip to the provider.
        val server = DocumentServer(
            contentResolver,
            WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
                .build(),
            uri, documentMime(ext),
        )

        web.webViewClient = object : WebViewClientCompat() {
            override fun onPageFinished(view: WebView, url: String) {
                // The viewers that search from inside the page need a way to answer, and a
                // paged document a way to report its pages and hear night mode
                if (PageChannel.handedTo(kind, pageSearches)) openChannel(view, kind)
            }

            /**
             * The renderer is a process of its own, and Android is free to kill it
             * when memory runs short. That happens most easily while Gander is in
             * the background and something heavy is starting in front of it, which
             * is exactly what tapping Share and picking a large app looks like.
             *
             * Not overriding this is not the neutral choice. The default returns
             * false, and false tells WebView to kill the whole application rather
             * than leave it holding a WebView it can no longer draw. So a document
             * left open in the background could take Gander down with it, with no
             * crash of ours behind it and nothing on screen to explain it.
             *
             * Returning true keeps the process, and the price is that this WebView
             * is finished: nothing may call into it again, so it is detached and
             * destroyed here and the reader is offered the document back.
             */
            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail
            ): Boolean {
                if (webView === view) dropPage(container, detail.didCrash())
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = server.respond(request)

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                if (isViewerPage(request.url)) return false
                // Nothing else is followed in the viewer. A link the reader tapped is offered to
                // them, issue #91; anything else goes nowhere.
                addressToOffer(request.url, request.isForMainFrame, request.hasGesture())
                    ?.let(::offerAddress)
                return true
            }
        }

        // A document gets its title bar out of the way while it is read. Only a document's page
        // is given the channel, which is how it is told what room to leave the bar at its top, so
        // a card keeps the bar above it.
        val floor = webViewFloorParamsFor(kind, web.settings.userAgentString)
        underFloorCard = floor.isNotEmpty()
        // A page handed the channel only to say where the reader is (keepsSpot), on an engine too
        // old to search itself, keeps the bar standing as in 2.13: its WebView's own search can
        // put a hit where a floating bar would cover it.
        val floats = pageSearches || kind.paged || kind.turnsOver
        if (PageChannel.handedTo(kind, pageSearches) && floats && !underFloorCard) {
            documentChrome = DocumentChrome(
                this, nightChrome, ::touchExplorationOn, channel::tell, fastScroll::keepBelowBar,
                ::padForBarsAndKeyboard, ::keepOverDocumentClear,
            ).apply { float() }
        }
        // Only where the page turns the WebView's own double tap off, or both would zoom
        doubleTapZoom = if (kind.zoomedOnDoubleTap) DoubleTapZoom(this, web) else null
        // Not consumed: the document still takes every touch
        web.setOnTouchListener { _, event ->
            documentChrome?.touched(event)
            doubleTapZoom?.touched(event)
            false
        }

        // Any scroll at all is what brings the readout up; the number in it comes from
        // the port. See PageReadout.show for why the two are separate.
        web.setOnScrollChangeListener { _, _, y, _, oldY ->
            readout.show()
            fastScroll.sync()
            documentChrome?.scrolled(y, oldY)
        }
        fastScroll.setUp(web, kind)

        container.addView(web, matchParent())
        // Out on the URL rather than over the port, so a page opens already turned over
        // instead of drawing itself white and then again. It is also the only route that
        // survives process death and the recreate() in showRendererGone, neither of which
        // leaves a port to send anything down.
        val night = if (kind.turnsOver && Settings.night(this)) 1 else 0
        loadedNight = night == 1
        // The page a Word document was left at, or the place any other Office document
        // was, goes the same way, for the same two reasons and one more: a document
        // that opened at the top and then jumped would spend its opening drawing a page
        // nobody asked to see.
        val keepsPosition = kind == FileKind.DOCX || kind.keepsSpot
        readout.positionKey = null
        readout.docPlace = null

        // Both looked up off the main thread, since both ask the provider, and the page's
        // fingerprint reads the start of the file itself. A provider that fetches a file
        // before handing it over, as a cloud one does, answers when it has it, and asked on
        // the main thread that held the whole viewer still for the length of a download. The
        // page waits for the answers, since it would be waiting on the same provider anyway.
        offMain({ (total, key, placeAt, resumeAt): Opening ->
            if (webView !== web) return@offMain
            server.total = total
            readout.positionKey = key
            // The load strategy is decided here, not in the page, so the headers we serve
            // and the loader the page picks cannot disagree
            val ranged = if (useRanges(total)) 1 else 0
            // The length goes on the URL too, when the provider gave one, because the
            // Content-Length a page sees is not ours. The WebView adds one of its own,
            // made from what the stream has to hand when it starts. Never 0, which is as
            // likely to be a provider that could not tell as a file that is empty, and an
            // empty one says so anyway when there is nothing to read.
            web.loadUrl(
                "https://$ASSET_HOST/assets/viewer/${kind.page}" +
                    "?name=${Uri.encode(name)}&ext=${Uri.encode(ext)}&ranged=$ranged" +
                    (if (total > 0) "&length=$total" else "") +
                    "&night=$night" +
                    (if (resumeAt > 1) "&resume=$resumeAt" else "") +
                    (placeAt?.let { "&at=${it.chapter}.${it.past}" } ?: "") +
                    // The zoom the phone itself asks for, which a sheet opens zoomed to
                    (if (kind == FileKind.XLSX) "&type=${readout.phoneTextZoom}" else "") +
                    // The room to leave at the top for the title bar floating over it, and at the
                    // foot for the phone's navigation bar
                    (documentChrome?.let { "&top=${it.heightDp()}&foot=${it.footDp()}" } ?: "") +
                    floor
            )
        }) { app ->
            val total = documentLength(app, uri)
            val key = if (keepsPosition) {
                Positions.keyFor(app.contentResolver, uri, total)?.let { positionKeyFor(kind, it) }
            } else {
                null
            }
            // The documents that count no pages reopen at the place they give
            val byPlace = kind.keepsSpot
            Opening(
                total, key,
                placeAt = if (byPlace) key?.let { Positions.place(app, it) } else null,
                resumeAt = if (byPlace) 0 else key?.let { Positions.page(app, it) } ?: 0,
            )
        }
    }

    /**
     * The key a document's position is filed under, given the fingerprint of its bytes.
     * The kind's name is part of it, since one file can open in two of them, a .doc as
     * prose and as a Word document, and a place counted in one is not a place in the other.
     */
    private fun positionKeyFor(kind: FileKind, fingerprint: String): String =
        "$fingerprint.${kind.name.lowercase()}"

    /** What a document's page is told before it loads that has to be asked of its provider: see [showWeb]. */
    private data class Opening(val total: Long, val key: String?, val placeAt: Positions.Place?, val resumeAt: Int)

    /**
     * Takes the WebView away, which can no longer show its document, and puts the card saying so
     * in its place: its renderer has gone.
     */
    private fun dropPage(container: FrameLayout, didCrash: Boolean) {
        if (webView == null) return
        dropWeb()
        showRendererGone(container, didCrash)
    }

    /** Takes the WebView out and lets it go: its renderer has gone. */
    private fun dropWeb() {
        val view = webView ?: return
        // A zoom still on its way would go on calling a WebView that has gone
        doubleTapZoom?.cancel()
        doubleTapZoom = null
        webView = null
        underFloorCard = false
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    /**
     * Puts a message and a way back where the document was, once its renderer has
     * gone. Reloading is a full restart of the activity rather than a fresh WebView
     * in place, because search holds the WebView it was wired to and a destroyed one
     * cannot answer findAllAsync; going through onCreate again rebuilds both together.
     */
    private fun showRendererGone(container: FrameLayout, didCrash: Boolean) {
        // Both search surfaces go until there is something to search again, and so
        // does the channel: its far end was in the renderer that just died, so it can
        // neither be asked anything nor answer. The activity restarts to get a working
        // one, which is where a new channel comes from.
        search.close()
        // Kept before it is forgotten, so Reload comes back to this page rather than the top.
        readout.save()
        val goneBar = findViewById<MaterialToolbar>(R.id.toolbar)
        // Night mode goes with the search item: the channel both of them speak over is
        // closed below, so leaving either on screen offers a control that does nothing, and
        // night mode would go on rewriting the stored preference at a port nothing hears.
        // Contents would do nothing either, and Print has no document to print until
        // Reload brings it back.
        takeDocumentControls()
        goneBar.subtitle = null
        readout.listedContents = emptyList()
        // The page can no longer answer Back either
        coverBackCallback.isEnabled = false
        closeChannel()
        // Back above the card, which has nothing to scroll that would bring back a bar gone out of sight
        documentChrome?.land()
        documentChrome = null

        // The card is the app's rather than the document's, so the parts around it go back to
        // the phone's colours along with the page that was dark
        nightChrome.show(false)
        container.removeAllViews()
        showCard(
            container,
            if (didCrash) R.string.render_gone_crashed else R.string.render_gone_reclaimed,
            R.string.render_gone_detail,
        )
    }

    /** A card where the document would be, saying why it isn't, with Reload, which starts the viewer again. */
    private fun showCard(container: FrameLayout, @StringRes title: Int, @StringRes detail: Int) {
        val card = layoutInflater.inflate(R.layout.view_render_gone, container, false)
        card.findViewById<TextView>(R.id.renderGoneTitle).setText(title)
        card.findViewById<TextView>(R.id.renderGoneDetail).setText(detail)
        card.findViewById<View>(R.id.renderGoneReload).setOnClickListener { recreate() }
        container.addView(card)
    }

    /**
     * What the two sources say about the engine, handed to [chromiumMajor] to
     * be read. Only the package lookup is wrapped, because getCurrentWebViewPackage
     * talks to the package manager and a provider in a bad state can throw, and it
     * is only made once the user agent has failed to answer.
     */
    private fun webViewChromiumMajor(userAgent: String?): Int? = chromiumMajor(userAgent) {
        runCatching { WebViewCompat.getCurrentWebViewPackage(this)?.versionName }.getOrNull()
    }

    /** Whether the WebView about to render cannot be swapped for a different one. */
    private fun webViewProviderIsLocked(): Boolean = runCatching {
        WebViewCompat.getCurrentWebViewPackage(this)?.packageName in LOCKED_WEBVIEW_PACKAGES
    }.getOrDefault(false)

    /**
     * The engine's own answers, resolved before [webViewFloorParams] reads them, and
     * only for a format with a floor: no other page needs them, so opening anything
     * else asks nothing.
     */
    private fun webViewFloorParamsFor(kind: FileKind, userAgent: String?): String {
        if (minChromiumMajor(kind) == null) return ""
        return webViewFloorParams(kind, webViewChromiumMajor(userAgent), webViewProviderIsLocked())
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    /** The scroll thumb and the page readout [bottom] px up from the screen's foot and [end] px in from its end. */
    private fun keepOverDocumentClear(bottom: Int, end: Int) {
        readout.place(readout.base + bottom)
        fastScroll.keepClear(bottom, end)
    }

    /**
     * The tap highlight goes as the viewer leaves, for the reason MainActivity.onPause gives: a
     * back swipe shows the frame drawn on the way out.
     */
    override fun onPause() {
        super.onPause()
        window.decorView.isPressed = false
        window.decorView.jumpDrawablesToCurrentState()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        documentChrome?.focusChanged(hasFocus)
    }

    // A mouse wheel or a touchpad scrolling a document moves its title bar as a finger does. Seen
    // here, before the WebView, which takes them in its own way.
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) documentChrome?.nudged()
        return super.dispatchGenericMotionEvent(event)
    }

    // And so do the keys that scroll it
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in SCROLL_KEYS) documentChrome?.nudged()
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        readout.save()
        super.onStop()
    }

    override fun onDestroy() {
        doubleTapZoom?.cancel()
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
