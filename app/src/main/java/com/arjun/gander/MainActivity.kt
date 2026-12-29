package com.arjun.gander

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings as AndroidSettings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    /**
     * What one pass over a location produced: the rows to draw, and whether this is a
     * first run and so wants the welcome block in place of the list.
     *
     * The flag is carried rather than inferred from an empty list. "This folder is empty"
     * and "nothing has ever been opened" both produce no rows and only the second one
     * replaces the screen.
     */
    private data class Screen(val rows: List<Row>, val welcome: Boolean = false)

    private data class Crumb(val treeUri: Uri, val docId: String, val label: String)

    private val stack = ArrayDeque<Crumb>()
    private val activeFilters = mutableSetOf<String>()

    /**
     * What the folder's search holds, issue #80, and null while its bar is closed. It narrows the
     * folder on screen only: going into another folder closes it, since what was typed was a
     * name in this one.
     */
    private var query: String? = null
    private val adapter = RowAdapter()
    private lateinit var toolbar: MaterialToolbar
    private lateinit var lockup: View
    private lateinit var progress: LinearProgressIndicator
    private lateinit var list: RecyclerView
    private lateinit var welcome: View
    private lateinit var fab: ExtendedFloatingActionButton
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var searchClose: View

    /**
     * The row, or every recent file, taken off the screen whose removal waits for its Undo bar to go, issue #39.
     *
     * Nothing is given back until then, because a released grant has no inverse: Android
     * takes a grant only from the picker, so an Undo made after it would have nothing to
     * restore. The row is only hidden meanwhile. The removal goes through when the bar
     * does, when another removal takes its place, or when this screen stops, since a bar
     * that has gone can no longer be answered.
     */
    private var pending: Pending? = null
    private var undoBar: Snackbar? = null

    /** The rows' URIs, which are what hides them, and what removing them does. */
    private class Pending(val uris: Set<String>, val commit: () -> Unit)

    /**
     * Where the rows are built.
     *
     * Reading a granted folder is a query to another app's DocumentsProvider, and so is
     * asking a tree for its display name. Either can be slow enough to freeze the screen: a
     * folder of a few thousand files, or a provider on an SD card or a cloud account.
     *
     * Single threaded on purpose: one folder is being looked at at a time, and it keeps
     * treeLabels below confined to one thread without a lock.
     */
    @androidx.annotation.VisibleForTesting
    internal var loader: java.util.concurrent.ExecutorService =
        Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /**
     * Bumped by every render. A load that finishes after another has been asked for is
     * dropped rather than drawn, since only the last describes where the reader is.
     */
    private var renderToken = 0

    /**
     * Whether a render that was to read the folder afresh was overtaken before it drew. The next
     * one reads it instead, or a letter typed straight after returning from a document would
     * narrow the listing from before it.
     */
    private var readOwed = false

    /**
     * Display names for granted trees, which cost a query each and never change while
     * the grant lasts. Read and written only on [loader], so it needs no synchronising.
     */
    private val treeLabels = mutableMapOf<String, String>()

    /**
     * The folder last read and what was in it, so that each letter typed in a search narrows the
     * rows without asking the provider for the whole folder again. Only [render] with `reread`
     * false uses it; every other render reads the folder afresh. Confined to [loader], like
     * [treeLabels].
     */
    private var listed: Pair<Crumb, List<ChildDoc>>? = null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // Out of a search first, which leaves the whole folder
            if (query != null) {
                closeSearch()
                return render(reread = false)
            }
            stack.removeLast()
            if (stack.isEmpty()) {
                activeFilters.clear()
            }
            render()
        }
    }

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) openInViewer(uri)
        }

    private val openTree =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                render()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        padForSystemBars(findViewById(R.id.root))

        toolbar = findViewById(R.id.toolbar)
        lockup = findViewById(R.id.lockup)
        toolbar.setNavigationOnClickListener { backCallback.handleOnBackPressed() }
        // render() rewrites the title and navigation icon on every resume and on
        // every folder change, but never touches the menu, so inflating once here
        // survives all of it.
        toolbar.inflateMenu(R.menu.main_menu)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_search -> { openSearch(); true }
                R.id.action_sort -> { showSortDialog(); true }
                R.id.action_filter -> { showFilterDialog(); true }
                R.id.action_share_app -> { shareGander(); true }
                R.id.action_about -> { showAbout(); true }
                else -> false
            }
        }
        progress = findViewById(R.id.loadProgress)
        list = findViewById(R.id.list)
        list.layoutManager = rowGrid(this, adapter)
        list.adapter = adapter
        ItemTouchHelper(SwipeToRemove(this, adapter)).attachToRecyclerView(list)

        // Built once here rather than on every render: the three kinds Gander Office
        // opens do not change while it is running, and the block itself is shown or
        // hidden, not rebuilt.
        welcome = findViewById(R.id.welcome)
        fillFormatGrid(findViewById(R.id.formatGrid))

        // Three controls, two destinations. The FAB and the welcome block's filled button
        // are the same action seen in two states of the screen, and the outlined button is
        // what the "+ Add a folder" row does once there is a list to put it in.
        fab = findViewById(R.id.openFab)
        // Only the Office types are offered to the picker: this fork opens nothing else.
        val openFile = View.OnClickListener { openDocument.launch(OFFICE_MIME_TYPES) }
        fab.setOnClickListener(openFile)
        findViewById<View>(R.id.openFileButton).setOnClickListener(openFile)
        findViewById<View>(R.id.addFolderButton).setOnClickListener { openTree.launch(null) }

        setUpSearch()
        restoreStack(savedInstanceState)
        restoreFilters(savedInstanceState)
        savedInstanceState?.getString(STATE_QUERY)?.let { saved ->
            query = saved
            searchInput.setText(saved)
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    /**
     * Keeps the reader where they were browsing across a configuration change.
     *
     * This activity is recreated on a rotation, a font size change, a theme change and a
     * multi-window resize, and [stack] is an ordinary field that would be lost with it, which
     * would drop the reader back to the root.
     *
     * Three parallel lists rather than a Parcelable Crumb: a crumb is a URI and two
     * strings, and this needs no new type, no @Parcelize plugin, and none of the
     * getParcelableArrayList deprecation dance.
     *
     * The rows are not saved with it. They come from a provider that may have changed
     * while the activity was gone, so onResume re-reads the folder rather than restoring
     * a stale listing of it.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_TREE_URIS, ArrayList(stack.map { it.treeUri.toString() }))
        outState.putStringArrayList(STATE_DOC_IDS, ArrayList(stack.map { it.docId }))
        outState.putStringArrayList(STATE_LABELS, ArrayList(stack.map { it.label }))
        outState.putStringArrayList(STATE_ACTIVE_FILTERS, ArrayList(activeFilters))
        query?.let { outState.putString(STATE_QUERY, it) }
    }

    private fun restoreFilters(state: Bundle?) {
        val saved = state?.getStringArrayList(STATE_ACTIVE_FILTERS) ?: return
        activeFilters.clear()
        activeFilters.addAll(saved)
    }

    private fun restoreStack(state: Bundle?) {
        val uris = state?.getStringArrayList(STATE_TREE_URIS) ?: return
        val docIds = state.getStringArrayList(STATE_DOC_IDS) ?: return
        val labels = state.getStringArrayList(STATE_LABELS) ?: return
        uris.indices.forEach { i ->
            stack.addLast(Crumb(uris[i].toUri(), docIds[i], labels[i]))
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    /**
     * Takes any tap highlight off before this screen leaves.
     *
     * A tap that opens a document starts a ripple, and the viewer covers this screen while it
     * is still fading. A back swipe then shows this screen as it was last drawn on the way out,
     * so the row that was tapped came back lit for a moment. The back arrow never showed it,
     * because it waits for this screen to draw again first.
     *
     * Here rather than on the way back in: clearing it in onStart was tried on a phone and
     * changed nothing, because the swipe shows frames drawn before onStart runs. Both lines are
     * needed. Unpressing starts the ripple's fade, and the fade is what would be drawn; the jump
     * ends it on the spot.
     *
     * The cost is that a tap which leaves the screen shows its highlight for a frame or two
     * rather than through the transition. The next screen sliding in is feedback enough.
     */
    override fun onPause() {
        super.onPause()
        window.decorView.isPressed = false
        window.decorView.jumpDrawablesToCurrentState()
    }

    /** A removal waiting on its Undo bar goes through, since nobody is here to answer it. */
    override fun onStop() {
        super.onStop()
        finishRemoving()
        undoBar?.dismiss()
    }

    private fun openInViewer(uri: Uri, folder: String? = null) {
        // By the viewer's internal name, which is what lets it trust the URI and file it
        // in Recents. See ViewerActivity.INTERNAL_VIEWER.
        startActivity(
            Intent()
                .setClassName(this, ViewerActivity.INTERNAL_VIEWER)
                .setData(uri)
                .putExtra(ViewerActivity.EXTRA_FOLDER, folder)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    /**
     * The app's only About surface. Carries the version, the fork's origin and original
     * author, the permission list read back out of Android, the manual update check (the
     * one network use in the app), and the file-types and licence texts.
     */
    private fun showAbout() {
        val view = layoutInflater.inflate(R.layout.dialog_about, null)

        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }
            .getOrNull().orEmpty()
        view.findViewById<TextView>(R.id.aboutVersion).text =
            getString(R.string.about_version, version)

        val permissions = requestedPermissions()
        val field = view.findViewById<TextView>(R.id.aboutPermissions)
        when {
            // Only when the package manager refused to answer. Printing "none"
            // for a question we could not ask would be the one dishonest thing
            // this dialog could do, so it says nothing at all instead.
            permissions == null ->
                view.findViewById<View>(R.id.aboutPermissionsCard).visibility = View.GONE
            permissions.isEmpty() -> field.setText(R.string.about_permissions_none)
            else -> field.text = permissions.joinToString("\n") {
                it.removePrefix("android.permission.")
            }
        }

        view.findViewById<View>(R.id.aboutAuthor)
            .setOnClickListener { openUrl(getString(R.string.url_author)) }
        view.findViewById<View>(R.id.aboutSource)
            .setOnClickListener { openUrl(getString(R.string.url_source)) }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.about_gander)
            .setView(view)
            .setPositiveButton(R.string.about_close, null)
            .show()

        view.findViewById<View>(R.id.aboutFileTypes).setOnClickListener {
            showBundledText(FILE_TYPES_ASSET, R.string.file_types_file_name, R.string.file_types_failed)
        }
        view.findViewById<View>(R.id.aboutLicences).setOnClickListener {
            showBundledText(LICENCES_ASSET, R.string.licences_file_name, R.string.licences_failed)
        }
        val status = view.findViewById<TextView>(R.id.aboutUpdateStatus)
        val checkRow = view.findViewById<View>(R.id.aboutCheckUpdate)
        checkRow.setOnClickListener { checkForUpdate(version, status, checkRow) }
        // Kept so the update flow can tell whether About is still on screen.
        aboutDialog = dialog
    }

    private var aboutDialog: AlertDialog? = null

    /**
     * The manual update check: the only network use in Gander Office, and only ever
     * from this button. One attempt, no retry; every failure is shown in words.
     * A newer release is offered first, and only a yes downloads it; the download
     * must match its published SHA-256 (an integrity check only) and be
     * signed with the installed copy's certificate before the system
     * installer sees it.
     */
    private fun checkForUpdate(current: String, status: TextView, row: View) {
        if (current.isEmpty()) {
            showUpdateError("讀不到目前版本，已停止檢查更新。")
            return
        }
        row.isEnabled = false
        status.visibility = View.VISIBLE
        status.setText(R.string.update_checking)
        Thread {
            val outcome = runCatching { UpdateCheck.fetchLatest(current) }
            main.post {
                row.isEnabled = true
                if (isDestroyed) return@post
                outcome.fold(
                    onSuccess = { release ->
                        when {
                            runCatching { UpdateCheck.isNewer(release.version, current) }
                                .getOrElse {
                                    status.text = it.message
                                    showUpdateError(it.message ?: "版本比對失敗。")
                                    return@fold
                                } -> offerUpdate(current, release, status, row)
                            else -> status.text =
                                getString(R.string.update_latest, current)
                        }
                    },
                    onFailure = { e ->
                        val message = e.message ?: "檢查更新失敗。"
                        status.text = message
                        showUpdateError(message)
                    },
                )
            }
        }.start()
    }

    private fun offerUpdate(
        current: String,
        release: UpdateCheck.Release,
        status: TextView,
        row: View,
    ) {
        val notes = release.notes.ifEmpty { getString(R.string.update_no_notes) }
            .take(MAX_UPDATE_NOTES_CHARS)
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_available_title, release.version))
            .setMessage(
                getString(
                    R.string.update_available_message, current, release.version, notes
                )
            )
            .setPositiveButton(R.string.update_download_install) { _, _ ->
                downloadAndInstall(current, release, status, row)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun downloadAndInstall(
        current: String,
        release: UpdateCheck.Release,
        status: TextView,
        row: View,
    ) {
        row.isEnabled = false
        status.visibility = View.VISIBLE
        status.setText(R.string.update_downloading)
        val dir = File(cacheDir, "updates")
        Thread {
            val outcome = runCatching {
                val apk = UpdateCheck.downloadVerified(release, dir, current)
                verifyDownloadedApk(apk, release)
                apk
            }
            main.post {
                row.isEnabled = true
                if (isDestroyed) return@post
                outcome.fold(
                    onSuccess = { apk -> installUpdate(apk, status) },
                    onFailure = { e ->
                        val message = e.message ?: "下載更新失敗。"
                        status.text = message
                        showUpdateError(message)
                    },
                )
            }
        }.start()
    }

    /**
     * After the SHA-256 passes and before the system installer sees the file:
     * the archive must be this app, at the version the release promised and a
     * newer versionCode, and signed with the same certificate as the
     * installed copy. The `.sha256` asset alone proves only that the download
     * is the file the release page describes, not who published it; the
     * signing-certificate fingerprint comparison is the publisher check, with
     * the system installer's own signature rules behind it. Everything is
     * read back with PackageManager (getPackageArchiveInfo with
     * GET_SIGNING_CERTIFICATES for the download) rather than trusted from the
     * release data. A refusal deletes the download and is shown as the
     * update's failure.
     */
    private fun verifyDownloadedApk(apk: File, release: UpdateCheck.Release) {
        fun versionCodeOf(info: PackageInfo): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        fun fingerprintsOf(info: PackageInfo): Set<String> {
            val certificates: List<ByteArray?> =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
                        .orEmpty()
                } else {
                    @Suppress("DEPRECATION")
                    info.signatures?.map { it.toByteArray() }.orEmpty()
                }
            return UpdateCheck.signingFingerprints(certificates)
        }
        try {
            val signingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val archive = packageManager.getPackageArchiveInfo(
                apk.absolutePath, signingFlags
            ) ?: throw UpdateCheck.UpdateException(
                "下載的安裝檔無法辨識，已刪除並停止安裝。"
            )
            val own = packageManager.getPackageInfo(packageName, signingFlags)
            UpdateCheck.checkArchiveIdentity(
                archivePackage = archive.packageName,
                archiveVersionCode = versionCodeOf(archive),
                archiveVersionName = archive.versionName,
                expectedVersion = release.version,
                ownPackage = packageName,
                ownVersionCode = versionCodeOf(own),
            )
            UpdateCheck.checkSigningFingerprints(
                ownFingerprints = fingerprintsOf(own),
                archiveFingerprints = fingerprintsOf(archive),
            )
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }

    /**
     * Hands a verified APK (SHA-256 integrity, identity and signing
     * certificate all checked) to the system installer. Without the install
     * permission Android would refuse silently from the reader's side, so that
     * case is explained and the way to the setting offered instead.
     */
    private fun installUpdate(apk: File, status: TextView) {
        if (!packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.update_install_permission_title)
                .setMessage(R.string.update_install_permission_message)
                .setPositiveButton(R.string.update_open_settings) { _, _ ->
                    runCatching {
                        startActivity(
                            Intent(
                                AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                "package:$packageName".toUri()
                            )
                        )
                    }.onFailure { showUpdateError(getString(R.string.update_no_installer)) }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            val message = getString(R.string.update_no_installer)
            status.text = message
            showUpdateError(message)
        }
    }

    private fun showUpdateError(message: String) {
        if (isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.update_failed_title)
            .setMessage(message)
            .setPositiveButton(R.string.about_close, null)
            .show()
    }

    /**
     * What Android says this install asks for, or null if it would not say.
     *
     * androidx.core declares DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION under our
     * own package name so libraries can registerReceiver safely. It is signature
     * level, self-granted and never shown to a user, which is why the permission
     * check in build.gradle.kts allowlists it as well. Anything else carrying our
     * package prefix is ours on the same reasoning, so drop those and report what
     * is left, which is the list Android would actually confront someone with.
     */
    private fun requestedPermissions(): List<String>? = runCatching {
        packageManager
            .getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
            .filterNot { it.startsWith("$packageName.") }
    }.getOrNull()

    /**
     * Shows a text page that ships in the APK, the licences or the file types, as
     * plain scrolling text. Upstream drew these with its Markdown viewer; that
     * format is not in this fork, and two pages of plain text need no renderer.
     * The text is set as text, never parsed, so nothing in it can act.
     */
    private fun showBundledText(asset: String, @StringRes name: Int, @StringRes failed: Int) {
        val text = runCatching {
            assets.open(asset).bufferedReader().use { it.readText() }
        }.getOrNull()
        if (text == null) {
            Toast.makeText(this, failed, Toast.LENGTH_SHORT).show()
            return
        }
        val pad = (24 * resources.displayMetrics.density).toInt()
        val body = TextView(this).apply {
            this.text = text
            setPadding(pad, pad / 2, pad, pad / 2)
            setTextIsSelectable(true)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(name)
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton(R.string.about_close, null)
            .show()
    }

    /**
     * Hands a URL to whichever browser the user has. Fetching is the manual
     * update check's alone; a link tapped here goes to the browser, not a fetch.
     */
    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
            .onFailure { Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show() }
    }

    private fun shareGander() {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name))
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_text, getString(R.string.url_site)))
        val chooser = Intent.createChooser(send, getString(R.string.share_app))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }
    }

    /**
     * Redraws the screen for wherever the reader is now.
     *
     * The toolbar changes at once and the list follows, because the title is known here
     * and the rows are not: they come from a provider that may be slow. Nothing is
     * cleared in the meantime, so returning from a document leaves the old list on
     * screen until the new one is ready rather than blinking through empty.
     */
    private fun render(reread: Boolean = true, fromTop: Boolean = false) {
        val here = stack.lastOrNull()
        backCallback.isEnabled = here != null
        drawBar()

        val token = ++renderToken
        // Delayed rather than shown at once. Most folders come back in a few
        // milliseconds, and a bar that appears and vanishes inside one frame reads as a
        // flicker rather than as progress.
        val announce = Runnable {
            if (token == renderToken && !isDestroyed) progress.visibility = View.VISIBLE
        }
        main.postDelayed(announce, RENDER_PROGRESS_DELAY_MS)
        // Read here, on the main thread, which is the only one that changes it
        val hidden = pending?.uris.orEmpty()
        val filters = activeFilters.toSet()
        val named = query.orEmpty()
        val read = reread || readOwed
        readOwed = read

        loader.execute {
            // Checked here as well as after, because loader is a single thread: without
            // this, tapping into a folder and straight back out makes the second read
            // wait for the whole of the first, which on the slow provider this exists
            // for is the wait it was meant to remove.
            if (token != renderToken) return@execute
            val screen = if (here == null) homeRows(hidden) else folderRows(here, filters, named, read)
            main.post {
                main.removeCallbacks(announce)
                if (token != renderToken || isDestroyed) return@post
                readOwed = false
                progress.visibility = View.GONE
                // Inside the token guard, so a slow load that finishes after the reader has
                // moved on cannot put the welcome block back over a folder they are in.
                welcome.visibility = if (screen.welcome) View.VISIBLE else View.GONE
                list.visibility = if (screen.welcome) View.GONE else View.VISIBLE
                adapter.submit(screen.rows)
                // A search narrows from the top of the list, where its first match is
                if (fromTop) list.scrollToPosition(0)
                if (screen.welcome) fab.hide() else fab.show()
                drawBar()
            }
        }
    }

    /** The title bar for where the reader is: the wordmark at home, a folder's name inside one. */
    private fun drawBar() {
        val here = stack.lastOrNull()
        // At the root the wordmark is the title, centred; inside a folder the title is the
        // folder's name, where Android puts it, beside the back arrow. A mark is an identity
        // and a folder name is a location, so these are two kinds of content sharing a slot
        // rather than one element that moves.
        toolbar.title = here?.label.orEmpty()
        lockup.visibility = if (here == null) View.VISIBLE else View.GONE
        toolbar.navigationIcon =
            if (here == null) null
            else androidx.appcompat.content.res.AppCompatResources.getDrawable(
                this, R.drawable.ic_back
            )
        toolbar.navigationContentDescription = getString(R.string.back)

        val inFolder = here != null
        searchBar.visibility = if (inFolder && query != null) View.VISIBLE else View.GONE
        searchClose.visibility = View.VISIBLE
        toolbar.menu.findItem(R.id.action_search)?.isVisible = inFolder && query == null
        toolbar.menu.findItem(R.id.action_sort)?.isVisible = inFolder
        toolbar.menu.findItem(R.id.action_filter)?.isVisible = inFolder
        toolbar.menu.findItem(R.id.action_share_app)?.isVisible = !inFolder
        toolbar.menu.findItem(R.id.action_about)?.isVisible = !inFolder

        val filterSummary = if (inFolder && activeFilters.isNotEmpty()) {
            SUPPORTED_FILTER_TYPES
                .map { it.badge }
                .filter { it in activeFilters }
                .joinToString(", ")
        } else {
            null
        }
        toolbar.subtitle = if (filterSummary != null) getString(R.string.filter_subtitle, filterSummary) else null
    }

    /**
     * Asks before a row goes, and calls [kept] if the answer is no. Removing a recent file or a
     * folder gives back Gander's access to it, and Android has no inverse for that, so once the
     * Undo bar has gone the way back is the system picker. The row is swiped away over a bin,
     * so the question says the file or folder itself stays where it is.
     */
    private fun askToRemove(
        title: Int,
        message: String,
        kept: () -> Unit,
        yes: Int = R.string.remove,
        remove: () -> Unit
    ) {
        var removing = false
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ ->
                removing = true
                remove()
            }
            .setNegativeButton(android.R.string.cancel, null)
            // Cancel, Back and a tap outside alike
            .setOnDismissListener { if (!removing) kept() }
            .create()
        dialog.show()
        // Tinted after show(): getButton returns null until the dialog is laid
        // out. Both buttons are set rather than only the destructive one,
        // because Gander's own primary is a burnt red: an error-coloured Remove
        // beside an untouched Cancel measures dE 4.6 on the light palette, near
        // enough to the 2.3 a person can notice that it marks nothing and only
        // makes Cancel look dangerous too. Standing the dismissive button down
        // to a neutral is what leaves the red meaning one thing.
        listOf(
            AlertDialog.BUTTON_POSITIVE to
                androidx.appcompat.R.attr.colorError,
            AlertDialog.BUTTON_NEGATIVE to
                com.google.android.material.R.attr.colorOnSurfaceVariant
        ).forEach { (which, attr) ->
            dialog.getButton(which).let {
                it.setTextColor(MaterialColors.getColor(it, attr))
            }
        }
    }

    /**
     * Hides the rows for [uris] and offers Undo, doing [commit] only once the offer has gone.
     * See [pending].
     */
    private fun removeLater(uris: Set<String>, commit: () -> Unit) {
        // One at a time: the bar for this one takes the last one's place
        finishRemoving()
        val removal = Pending(uris, commit)
        pending = removal
        render()
        undoBar = Snackbar.make(list, R.string.removed, Snackbar.LENGTH_LONG)
            // Above the Open a file button rather than over it. The button is up while the bar
            // is, since a row being removed still counts in homeRows' first run test.
            .setAnchorView(fab)
            .setAction(R.string.undo) {
                if (pending === removal) {
                    pending = null
                    render()
                }
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(bar: Snackbar, event: Int) {
                    if (event != DISMISS_EVENT_ACTION && pending === removal) {
                        finishRemoving()
                        render()
                    }
                }
            })
            .also { it.show() }
    }

    /** The button that removes all of [entries], the recent files on screen, at once. Issue #108. */
    private fun clearRecents(entries: List<Recents.Entry>) =
        Row.Action(getString(R.string.clear_recents), getString(R.string.clear_recents_spoken)) {
            askToRemove(
                R.string.clear_recents_title,
                getString(R.string.clear_recents_message),
                kept = {},
                yes = R.string.clear_recents
            ) {
                val uris = entries.map { it.uri }.toSet()
                removeLater(uris) {
                    Recents.removeAll(this, uris)
                }
            }
        }

    /** Carries out the removal waiting on an Undo bar, if one is. */
    private fun finishRemoving() {
        val removal = pending ?: return
        pending = null
        removal.commit()
    }

    /** The home screen, without the rows for [hidden], whose removal waits on its Undo bar. */
    private fun homeRows(hidden: Set<String>): Screen {
        val recents = Recents.all(this)
        // Labelled first, then sorted. sortedBy runs its selector on every comparison,
        // so naming the tree inside it cost a provider query per comparison rather than
        // one per folder.
        val roots = contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
            .map { it to treeLabel(it.uri) }
            .sortedBy { (_, label) -> label.lowercase() }

        // Nothing opened and nothing granted is a first run, and a first run gets the
        // welcome block in place of the list rather than two empty headings above three
        // paragraphs about what this is. Once either has happened the reader knows, and
        // the ordinary list comes back for good. A row waiting on its Undo bar still
        // counts, so undoing the last one never has to bring the list back.
        if (recents.isEmpty() && roots.isEmpty()) return Screen(emptyList(), welcome = true)
        // A folder waiting on its Undo bar takes its files' rows out with it. Its URI is the
        // tree's alone, where a file's goes on to name the file.
        val hiddenFolder = hidden.singleOrNull()?.toUri()?.takeIf { it.pathSegments.size == 2 }?.let(Recents::folderOf)
        val shownRecents = recents.filter {
            it.uri !in hidden && (hiddenFolder == null || Recents.folderOf(it.uri.toUri()) != hiddenFolder) &&
                FileKind.detect(it.name.substringAfterLast('.', "").lowercase(), null) != FileKind.UNSUPPORTED
        }
        val shownRoots = roots.filter { (perm, _) -> perm.uri.toString() !in hidden }

        val rows = mutableListOf<Row>()
        rows += Row.Header(
            getString(R.string.recent_files),
            // One file is swiped away as quickly
            if (shownRecents.size > 1) clearRecents(shownRecents) else null
        )
        if (shownRecents.isEmpty()) {
            rows += Row.Hint(getString(R.string.no_recents_hint))
        } else {
            shownRecents.forEach { r ->
                val (badge, color) = badgeFor(r.name, null)
                val uri = r.uri.toUri()
                rows += Row.Item(
                    badge, color, r.name,
                    DateUtils.getRelativeTimeSpanString(r.time).toString(),
                    onClick = { openInViewer(uri) },
                    onRemove = { kept ->
                        // A folder's file stays open through the folder, so it loses nothing
                        val inFolder = Recents.folderOf(uri) != null
                        askToRemove(
                            R.string.remove_recent_title,
                            getString(
                                if (inFolder) R.string.remove_recent_in_folder_message else R.string.remove_recent_message,
                                r.name
                            ),
                            kept
                        ) {
                            removeLater(setOf(r.uri)) {
                                Recents.remove(this, r.uri)
                            }
                        }
                    }
                )
            }
        }
        rows += Row.Header(getString(R.string.folders))
        if (shownRoots.isEmpty()) rows += Row.Hint(getString(R.string.no_folders_hint))
        shownRoots.forEach { (perm, label) ->
            rows += Row.Item(
                FOLDER_BADGE, DIR_COLOR, label, null,
                onClick = {
                    enter(Crumb(perm.uri, DocumentsContract.getTreeDocumentId(perm.uri), label))
                },
                onRemove = { kept ->
                    askToRemove(
                        R.string.remove_folder_title,
                        getString(R.string.remove_folder_message, label),
                        kept
                    ) {
                        removeLater(setOf(perm.uri.toString())) {
                            // Write as well as read: a build that could rename files took both
                            // for a folder, and giving back only the read half left the write
                            // half behind, out of sight, since the list shows read grants only.
                            // Releasing a half that is not held changes nothing.
                            runCatching {
                                contentResolver.releasePersistableUriPermission(
                                    perm.uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                )
                            }
                            Recents.forgetFolder(this, perm.uri)
                        }
                    }
                }
            )
        }
        rows += Row.Item(ADD_BADGE, ADD_COLOR, getString(R.string.add_folder), null,
            onClick = { openTree.launch(null) })
        // The first run's tip, which goes with the welcome block: neither the button nor the
        // Add row opens a file from another app.
        rows += Row.Hint(getString(R.string.open_with_hint))
        return Screen(rows)
    }

    private fun folderRows(crumb: Crumb, filters: Set<String>, named: String, reread: Boolean): Screen {
        // A folder its provider can't read says so, and isn't kept, so the next look asks again
        val children = listed?.takeIf { !reread && it.first == crumb }?.second
            ?: childrenOf(contentResolver, crumb.treeUri, crumb.docId)?.also { listed = crumb to it }
            ?: return Screen(listOf(Row.Hint(getString(R.string.folder_unreadable)))).also { listed = null }

        val sortOrder = Settings.sortOrder(this)
        val (allDirs, files) = orderChildren(children, sortOrder)
        val folded = foldForSearch(named)
        val dirs = allDirs.filter { nameMatches(it.name, folded) }

        // Office files only: a folder's other files are not this fork's to open, and
        // listing them would only lead to the unsupported card.
        val filteredFiles = files.filter { f ->
            FileKind.detect(f.name.substringAfterLast('.', "").lowercase(), f.mime) != FileKind.UNSUPPORTED &&
                nameMatches(f.name, folded) && (filters.isEmpty() || badgeFor(f.name, f.mime).first in filters)
        }

        val rows = mutableListOf<Row>()
        dirs.forEach { d ->
            rows += Row.Item(FOLDER_BADGE, DIR_COLOR, d.name, null, onClick = {
                enter(Crumb(crumb.treeUri, d.docId, d.name))
            })
        }
        filteredFiles.forEach { f ->
            val (badge, color) = badgeFor(f.name, f.mime)
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(crumb.treeUri, f.docId)
            val subtitle = listOfNotNull(
                Formatter.formatShortFileSize(this, f.size).takeIf { f.size > 0 },
                DateUtils.getRelativeTimeSpanString(f.modified).toString()
                    .takeIf { f.modified > 0 }
            ).joinToString(" · ").ifEmpty { null }
            rows += Row.Item(
                badge, color, f.name, subtitle,
                onClick = { openInViewer(fileUri, crumb.docId) }
            )
        }
        if (rows.isEmpty()) {
            val emptyMsg = when {
                named.isNotEmpty() -> getString(R.string.search_empty, named)
                filters.isNotEmpty() -> getString(R.string.filter_empty)
                else -> getString(R.string.empty_folder)
            }
            rows += Row.Hint(emptyMsg)
        }
        return Screen(rows)
    }

    /**
     * Cached: the name of a granted tree costs a query and does not change. A provider that can't
     * answer, as a cloud app not yet signed in, leaves its id to go by, which isn't kept, so the
     * next look asks again.
     */
    private fun treeLabel(uri: Uri): String {
        treeLabels[uri.toString()]?.let { return it }
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return "Folder"
        val name = runCatching {
            contentResolver.query(
                DocumentsContract.buildDocumentUriUsingTree(uri, id),
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        if (name != null) treeLabels[uri.toString()] = name
        return name ?: id.substringAfterLast(':').ifEmpty { id }
    }

    /**
     * Draws the three tiles of the welcome grid: DOC, XLS and PPT.
     *
     * The grid is filled here rather than declared in the layout so that the first
     * screen cannot end up naming a different set of things from the rows underneath
     * it. The tint is the same call the adapter makes on a real row.
     */
    private fun fillFormatGrid(grid: ViewGroup) {
        WELCOME_BADGES.forEach { (label, color) ->
            val tile = layoutInflater.inflate(R.layout.view_welcome_tile, grid, false) as TextView
            tile.text = label
            tile.background.mutate().setTint(color)
            grid.addView(tile)
        }
        // One description for all three, and screenReaderFocusable is what makes the grid a
        // single stop rather than a container TalkBack walks into.
        grid.contentDescription = getString(R.string.what_it_opens)
        ViewCompat.setScreenReaderFocusable(grid, true)
    }

    /** Goes into a folder, leaving any search behind in the one it was typed in. */
    private fun enter(crumb: Crumb) {
        closeSearch()
        stack.addLast(crumb)
        render()
    }

    /** Wires the folder's search bar, which [drawBar] shows while [query] is not null. */
    private fun setUpSearch() {
        searchBar = findViewById(R.id.folderSearchBar)
        searchInput = findViewById(R.id.folderSearchInput)
        searchClose = findViewById(R.id.folderSearchClose)
        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val typed = s?.toString().orEmpty()
                // Closing the bar empties the box, and restoring one fills it, neither of which is typing
                if (query == null || typed == query) return
                query = typed
                render(reread = false, fromTop = true)
            }
        })
        // The rows narrow as each letter is typed, so the keyboard's search key only puts it away
        searchInput.setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        searchClose.setOnClickListener {
            closeSearch()
            render(reread = false)
        }
    }

    private fun openSearch() {
        query = ""
        drawBar()
        searchInput.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Closes the search bar and forgets what was in it. The caller redraws. */
    private fun closeSearch() {
        if (query == null) return
        hideKeyboard()
        query = null
        searchInput.text.clear()
        searchInput.clearFocus()
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun showSortDialog() {
        val orders = Settings.SortOrder.values()
        val current = Settings.sortOrder(this)
        val items = orders.map { getString(it.labelRes) }.toTypedArray()
        val checkedItem = orders.indexOf(current).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_by)
            .setSingleChoiceItems(items, checkedItem) { dialog, which ->
                Settings.setSortOrder(this, orders[which])
                render()
                dialog.dismiss()
            }
            .show()
    }

    private fun showFilterDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_filter, null)
        val container = view.findViewById<ViewGroup>(R.id.filterItemsContainer)
        val resetBtn = view.findViewById<View>(R.id.resetFilterButton)

        val tempSelected = activeFilters.toMutableSet()
        val checkBoxes = mutableListOf<MaterialCheckBox>()

        SUPPORTED_FILTER_TYPES.forEach { item ->
            val row = layoutInflater.inflate(R.layout.dialog_filter_item, container, false)
            val badge = row.findViewById<TextView>(R.id.filterBadge)
            val title = row.findViewById<TextView>(R.id.filterTitle)
            val checkbox = row.findViewById<MaterialCheckBox>(R.id.filterCheckbox)

            badge.text = item.badge
            badge.background.mutate().setTint(item.color)
            title.setText(item.labelRes)
            checkbox.isChecked = item.badge in tempSelected
            checkBoxes += checkbox

            row.setOnClickListener {
                checkbox.isChecked = !checkbox.isChecked
                if (checkbox.isChecked) {
                    tempSelected += item.badge
                } else {
                    tempSelected -= item.badge
                }
            }

            container.addView(row)
        }

        resetBtn.setOnClickListener {
            tempSelected.clear()
            checkBoxes.forEach { it.isChecked = false }
        }

        MaterialAlertDialogBuilder(this)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                activeFilters.clear()
                activeFilters.addAll(tempSelected)
                render()
            }
            .show()
    }

    override fun onDestroy() {
        // Anything already queued still runs to completion and the thread ends with it,
        // rather than outliving the activity it was drawing.
        loader.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val MAX_UPDATE_NOTES_CHARS = 4000
        const val LICENCES_ASSET = "licences.md"

        /** Every extension Gander opens, by kind. FileKindTest holds it to the extension table. */
        const val FILE_TYPES_ASSET = "file_types.md"

        /** The Office types the file picker is offered. */
        val OFFICE_MIME_TYPES = arrayOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/msword",
            "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint",
        )

        /** How long a folder may take to read before the screen says anything about it. */
        const val RENDER_PROGRESS_DELAY_MS = 150L

        /** Where the reader had browsed to, kept across a configuration change. */
        const val STATE_TREE_URIS = "stack.treeUris"
        const val STATE_DOC_IDS = "stack.docIds"
        const val STATE_LABELS = "stack.labels"
        const val STATE_ACTIVE_FILTERS = "active_filters"
        const val STATE_QUERY = "folder_query"
    }
}
