package com.arjun.gander

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.DocumentsContract
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.concurrent.Executor
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * The viewer, driven by the intents that really reach it.
 *
 * The WebView is Robolectric's shadow, so nothing here renders a document.
 * What it can answer is everything decided before the renderer runs: which
 * surface a file gets, what URL the page is loaded from, and what the request
 * interceptor serves. The rendering itself is tested in tests/viewer and on a
 * device.
 */
@RunWith(AndroidJUnit4::class)
class ViewerActivityTest {

    @get:Rule val closing = ClosesActivities()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FixtureProvider.install()
    }

    // ---------------------------------------------------------------
    // Launching
    // ---------------------------------------------------------------

    private fun view(uri: Uri, type: String? = null): ActivityController<ViewerActivity> {
        val intent = Intent(context, ViewerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, type ?: context.contentResolver.getType(uri))
        return start(intent)
    }

    /**
     * The viewer for [intent], with what it asks of the provider before the page loads asked
     * inline, so the page has loaded by the time this returns.
     */
    private fun start(intent: Intent): ActivityController<ViewerActivity> {
        val controller = closing.build(ViewerActivity::class.java, intent)
        controller.get().documentLoader = Executor { it.run() }
        return controller.setup().also { shadowOf(Looper.getMainLooper()).idle() }
    }

    /**
     * Runs the main thread until [done], or for ten seconds: the check after it says what was
     * waited for.
     */
    private fun waitUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The viewer Android makes in this one's place, from the state it [saved], as after a turn of the phone. */
    private fun ActivityController<ViewerActivity>.madeAgain(
        saved: Bundle = Bundle().also { saveInstanceState(it) },
    ): ActivityController<ViewerActivity> {
        val again = closing.build(ViewerActivity::class.java, intent)
        again.get().documentLoader = Executor { it.run() }
        return again.setup(saved).also { shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun open(fixture: String): ActivityController<ViewerActivity> =
        view(FixtureProvider.uriFor(fixture))

    /** The same, the way Gander's own screens open it: by the viewer's internal name. */
    private fun viewFromGander(uri: Uri, type: String? = null): ActivityController<ViewerActivity> {
        val intent = Intent()
            .setClassName(context, ViewerActivity.INTERNAL_VIEWER)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, type ?: context.contentResolver.getType(uri))
        return closing.build(ViewerActivity::class.java, intent).setup()
    }

    /** [start] for a file one of Gander's own lists opens, by the viewer's internal name and with no type. */
    private fun startInGander(uri: Uri): ActivityController<ViewerActivity> =
        start(Intent().setComponent(ComponentName(context, ViewerActivity.INTERNAL_VIEWER)).setData(uri))

    private fun ActivityController<ViewerActivity>.container(): FrameLayout =
        get().findViewById(R.id.container)

    private fun ActivityController<ViewerActivity>.webView(): WebView? =
        container().children.filterIsInstance<WebView>().firstOrNull()

    private fun ActivityController<ViewerActivity>.loadedUrl(): String =
        shadowOf(webView()!!).lastLoadedUrl

    /**
     * The viewer page a file was given, or that it was given none and went to a native view, or
     * that none has loaded yet: a viewer made again asks its provider off the main thread first.
     */
    private fun ActivityController<ViewerActivity>.pageName(): String {
        val web = webView() ?: return "a native view"
        val url = shadowOf(web).lastLoadedUrl ?: return "no page yet"
        return url.substringAfter("viewer/").substringBefore('?')
    }

    private fun ActivityController<ViewerActivity>.toolbarItem(id: Int) =
        get().findViewById<MaterialToolbar>(R.id.toolbar).menu.findItem(id)

    /** The line under the file's name in the title bar, or null where there is none. */
    private fun ActivityController<ViewerActivity>.underTheName(): String? =
        get().findViewById<MaterialToolbar>(R.id.toolbar).subtitle?.toString()

    /** How many channels the page was handed once it had loaded. */
    private fun ActivityController<ViewerActivity>.channels(): Int {
        val web = webView()!!
        web.webViewClient.onPageFinished(web, loadedUrl())
        return shadowOf(web).createdPorts.size
    }

    // ---------------------------------------------------------------
    // Which surface a file gets
    // ---------------------------------------------------------------

    @Test
    fun eachOfficeFormatGetsItsOwnPage() {
        mapOf(
            "report.docx" to "docx.html",
            "legacy.doc" to "prose.html",
            "budget.xlsx" to "xlsx.html",
            "budget.xls" to "xlsx.html",
            "deck.pptx" to "pptx.html",
            "outline.ppt" to "prose.html",
            // Everything else, relatives included, gets the unsupported card:
            // this fork opens Word, Excel and PowerPoint only.
            "budget.csv" to "unsupported.html",
            "notes.md" to "unsupported.html",
            "page.htm" to "unsupported.html",
            "plain.txt" to "unsupported.html",
            "icon.svg" to "unsupported.html",
            "anim.gif" to "unsupported.html",
            "bracket.stl" to "unsupported.html",
            "plate.dxf" to "unsupported.html",
            "unknown.xyz" to "unsupported.html",
            "opaque.xyz" to "unsupported.html",
            "six-pages.pdf" to "unsupported.html",
            "archive.zip" to "unsupported.html",
        ).forEach { (fixture, page) ->
            val url = open(fixture).loadedUrl()
            assertThat("$fixture -> ${url.substringAfter("viewer/").substringBefore('?')}")
                .isEqualTo("$fixture -> $page")
        }
    }

    /**
     * The Office relatives upstream opened — macro-enabled, templates, shows — are not
     * Word, Excel or PowerPoint documents here, whatever type Android gives them: the card.
     */
    @Test
    fun theOfficeRelativesGetTheUnsupportedCard() {
        for (fixture in listOf(
            "report.docm", "report.dotx", "budget.xltx", "budget.xlsm", "budget.ods",
            "deck.ppsx", "deck.pptm", "deck.potx", "letter.odt", "memo.rtf",
            "captions.srt", "playlist.m3u",
        )) {
            assertThat("$fixture -> ${open(fixture).pageName()}").isEqualTo("$fixture -> unsupported.html")
        }
    }

    /** Search is offered on the Office pages, whose words there are to search. */
    @Test
    fun anOfficeDocumentOffersSearch() {
        for (fixture in listOf("report.docx", "budget.xlsx", "deck.pptx", "legacy.doc")) {
            assertWithMessage(fixture).that(open(fixture).toolbarItem(R.id.action_search).isVisible).isTrue()
        }
    }

    /**
     * A Word document's night mode, page counter and Go to page go over the channel, so its page
     * gets one below Chromium 105 too, where it is too old to search itself.
     */
    @Test
    fun aWordDocumentGetsTheChannelOnAWebViewTooOldToSearchIt() {
        setWebView("104.0.5112.97")
        fun loaded(fixture: String) = open(fixture).also {
            val web = it.webView()!!
            web.webViewClient.onPageFinished(web, it.loadedUrl())
        }
        val word = loaded("report.docx")
        val channels = shadowOf(word.webView()!!).createdPorts
        assertThat(channels).hasSize(1)
        val menu = word.get().findViewById<MaterialToolbar>(R.id.toolbar).menu
        assertThat(menu.findItem(R.id.action_night_mode).isVisible).isTrue()
        menu.performIdentifierAction(R.id.action_night_mode, 0)
        // After the title bar's height, which the channel carries as it opens
        val bar = PortCommand.barHeight(word.get().documentChrome!!.heightDp())
        assertThat(channels[0][0].outgoingMessages).containsExactly(bar, "i1").inOrder()
    }

    /** So does a legacy .doc's, for its night mode, which the prose page shares with Word's. */
    @Test
    fun aProseDocumentGetsTheChannelOnAWebViewTooOldToSearchIt() {
        setWebView("104.0.5112.97")
        val prose = open("legacy.doc")
        val web = prose.webView()!!
        web.webViewClient.onPageFinished(web, prose.loadedUrl())
        val channels = shadowOf(web).createdPorts
        assertThat(channels).hasSize(1)
        val menu = prose.get().findViewById<MaterialToolbar>(R.id.toolbar).menu
        assertThat(menu.findItem(R.id.action_night_mode).isVisible).isTrue()
        menu.performIdentifierAction(R.id.action_night_mode, 0)
        val bar = PortCommand.barHeight(prose.get().documentChrome!!.heightDp())
        assertThat(channels[0][0].outgoingMessages).containsExactly(bar, "i1").inOrder()
    }

    /**
     * A sheet has Night mode too (#87), where it followed the phone's theme: it opens in whatever
     * Night mode is, and the menu turns it, over the port its search already has.
     */
    @Test
    fun aSheetOpensInNightModeAndTheMenuTurnsIt() {
        Settings.setNight(context, true)
        val sheet = open("budget.xlsx")
        val web = sheet.webView()!!
        assertThat(sheet.loadedUrl()).contains("&night=1")
        web.webViewClient.onPageFinished(web, sheet.loadedUrl())
        val channels = shadowOf(web).createdPorts
        assertThat(channels).hasSize(1)
        val item = sheet.get().findViewById<MaterialToolbar>(R.id.toolbar).menu.findItem(R.id.action_night_mode)
        assertThat(item.isVisible).isTrue()
        assertThat(item.isChecked).isTrue()
        sheet.get().findViewById<MaterialToolbar>(R.id.toolbar).menu.performIdentifierAction(R.id.action_night_mode, 0)
        assertThat(channels[0][0].outgoingMessages).contains("i0")
        assertThat(Settings.night(context)).isFalse()
    }

    /** The file name reaches the page, so it can title itself. */
    @Test
    fun thePageIsToldTheFileName() {
        val uri = FixtureProvider.uriNamed("report.docx", "Alder Court.docx")
        assertThat(view(uri).loadedUrl()).contains("name=Alder%20Court.docx")
    }

    @Test
    fun theToolbarShowsTheDocumentName() {
        val uri = FixtureProvider.uriNamed("report.docx", "Alder Court.docx")
        val toolbar = view(uri).get()
            .findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        assertThat(toolbar.title.toString()).isEqualTo("Alder Court.docx")
    }

    // ---------------------------------------------------------------
    // Unknown formats, issue #51
    // ---------------------------------------------------------------

    /** One that does not keeps the card, with nothing under its name and no channel. */
    @Test
    fun anUnknownFormatThatIsNotTextKeepsItsCard() {
        val controller = open("opaque.xyz")
        assertThat(controller.pageName()).isEqualTo("unsupported.html")
        assertThat(controller.underTheName()).isNull()
        assertThat(controller.channels()).isEqualTo(0)
    }

    /** One that cannot be read is not text either, and gets the card it always had. */
    @Test
    fun anUnknownFormatThatCannotBeReadKeepsItsCard() {
        val gone = File(context.cacheDir, "never-written.xyz")
        val controller = view(FixtureProvider.install().add("gone.xyz", gone))
        assertThat(controller.pageName()).isEqualTo("unsupported.html")
        assertThat(controller.underTheName()).isNull()
    }

    /** An Office document goes without a line under its name. */
    @Test
    fun aKnownFormatSaysNothingUnderItsName() {
        for (fixture in listOf("report.docx", "budget.xlsx", "deck.pptx", "legacy.doc")) {
            assertWithMessage(fixture).that(open(fixture).underTheName()).isNull()
        }
    }

    /** Word's single-file XML named .doc opens in the Word page, which zips it back up. */
    @Test
    fun aWordXmlPackageDocOpensInTheWordPage() {
        val controller = view(FixtureProvider.uriNamed("word-package.doc", "certificate.doc"))
        assertThat(controller.pageName()).isEqualTo("docx.html")
        assertThat(controller.underTheName()).isNull()
    }

    /** A mail app may hand over only the type, with no extension on the name, and it still goes there. */
    @Test
    fun aWordXmlPackageTypedAsWordOpensInTheWordPage() {
        val uri = FixtureProvider.uriNamed("word-package.doc", "certificate")
        assertThat(view(uri, "application/msword").pageName()).isEqualTo("docx.html")
    }

    /** The legacy Office files still go to the prose page, read the same way. */
    @Test
    fun theProsePageKeepsItsOwnFiles() {
        for ((fixture, name) in listOf(
            "legacy.doc" to "old.doc", "outline.ppt" to "survey.ppt",
        )) {
            assertWithMessage(name).that(view(FixtureProvider.uriNamed(fixture, name)).pageName())
                .isEqualTo("prose.html")
        }
    }

    /** A PowerPoint 97-2003 file goes to the prose page by its type alone, as a mail app may send one. */
    @Test
    fun anOlderPowerPointTypedAsOneOpensInTheProsePage() {
        val uri = FixtureProvider.uriNamed("outline.ppt", "survey")
        assertThat(view(uri, "application/vnd.ms-powerpoint").pageName()).isEqualTo("prose.html")
    }

    /** A .pptx renamed .ppt is a zip, which the prose page would take for an OpenDocument, so it goes to the slides. */
    @Test
    fun aPptxNamedPptOpensAsSlides() {
        assertThat(view(FixtureProvider.uriNamed("deck.pptx", "deck.ppt")).pageName()).isEqualTo("pptx.html")
    }

    /** When the renderer under the page goes, the page goes with it and no line is left. */
    @Test
    fun theLineGoesWithARendererThatHasGone() {
        val controller = open("report.docx")
        assertThat(controller.webView()).isNotNull()
        val web = controller.webView()!!
        web.webViewClient.onRenderProcessGone(web, rendererReclaimed())
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.webView()).isNull()
        assertThat(controller.underTheName()).isNull()
    }

    /**
     * With no working WebView, as while Android System WebView updates, a document gets a card
     * saying so, where it was a crash, and nothing on the toolbar speaks to a page that isn't there.
     */
    @Test
    @Config(shadows = [ShadowMissingWebView::class])
    fun withNoWorkingWebViewADocumentGetsACardRatherThanACrash() {
        // So Print would be offered, as on a phone
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_PRINTING, true)
        val controller = open("report.docx")
        assertThat(controller.webView()).isNull()
        assertThat(controller.get().findViewById<TextView>(R.id.renderGoneTitle).text.toString())
            .isEqualTo(context.getString(R.string.no_webview))
        for (item in listOf(R.id.action_search, R.id.action_night_mode, R.id.action_print)) {
            assertWithMessage(context.resources.getResourceEntryName(item))
                .that(controller.toolbarItem(item).isVisible).isFalse()
        }
    }

    // ---------------------------------------------------------------
    // Ranged loading
    // ---------------------------------------------------------------

    /** Below the threshold, the page is told to read the file whole. */
    @Test
    fun aSmallDocumentIsNotRanged() {
        assertThat(open("report.docx").loadedUrl()).contains("ranged=0")
    }

    /**
     * Above it, both sides switch together: the page uses the ranged loader
     * and the interceptor starts offering ranges. They are decided from the
     * one number so they cannot disagree.
     */
    @Test
    fun aLargeDocumentIsRanged() {
        val big = Fixtures.sized("big.docx", (RANGE_THRESHOLD_BYTES + 1).toInt())
        val uri = FixtureProvider.install().add("big.docx", big)
        assertThat(view(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document").loadedUrl()).contains("ranged=1")
    }

    // ---------------------------------------------------------------
    // Serving the document
    // ---------------------------------------------------------------

    private class Request(
        private val url: Uri,
        private val headers: Map<String, String>,
        private val tapped: Boolean = false,
        private val mainFrame: Boolean = tapped,
    ) : WebResourceRequest {
        override fun getUrl() = url
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = tapped
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = headers
    }

    private fun ActivityController<ViewerActivity>.serve(
        path: String,
        range: String? = null
    ): WebResourceResponse? {
        val web = webView()!!
        val headers = range?.let { mapOf("Range" to it) } ?: emptyMap()
        return web.webViewClient.shouldInterceptRequest(
            web, Request(Uri.parse("https://appassets.androidplatform.net$path"), headers)
        )
    }

    @Test
    fun theDocumentIsServedWholeWhenNoRangeIsAskedFor() {
        val response = open("report.docx").serve("/doc/file.docx")!!
        assertThat(response.statusCode).isEqualTo(200)
        assertThat(response.mimeType).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        assertThat(response.responseHeaders["Content-Length"])
            .isEqualTo(Fixtures.file("report.docx").length().toString())
        assertThat(response.data.readBytes()).isEqualTo(Fixtures.bytes("report.docx"))
    }

    /** A small document never offers ranges, so a Range header is ignored. */
    @Test
    fun aRangeAskedOfASmallDocumentIsAnsweredWithTheWholeThing() {
        val response = open("report.docx").serve("/doc/file.docx", "bytes=0-99")!!
        assertThat(response.statusCode).isEqualTo(200)
        assertThat(response.responseHeaders).doesNotContainKey("Accept-Ranges")
    }

    @Test
    fun aRangeableDocumentAnswersARangeWithExactlyThoseBytes() {
        val size = (RANGE_THRESHOLD_BYTES + 512).toInt()
        val big = Fixtures.sized("ranged.docx", size)
        val uri = FixtureProvider.install().add("ranged.docx", big)
        val controller = view(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")

        val response = controller.serve("/doc/file.docx", "bytes=100-199")!!

        assertThat(response.statusCode).isEqualTo(206)
        assertThat(response.reasonPhrase).isEqualTo("Partial Content")
        assertThat(response.responseHeaders["Content-Range"])
            .isEqualTo("bytes 100-199/$size")
        assertThat(response.responseHeaders["Content-Length"]).isEqualTo("100")
        assertThat(response.data.readBytes()).hasLength(100)
    }

    @Test
    fun aRangeableDocumentAdvertisesThatItAcceptsRanges() {
        val big = Fixtures.sized("ranged2.docx", (RANGE_THRESHOLD_BYTES + 1).toInt())
        val uri = FixtureProvider.install().add("ranged2.docx", big)
        val response = view(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document").serve("/doc/file.docx")!!
        assertThat(response.responseHeaders["Accept-Ranges"]).isEqualTo("bytes")
    }

    @Test
    fun anUnsatisfiableRangeFallsBackToTheWholeDocument() {
        val big = Fixtures.sized("ranged3.docx", (RANGE_THRESHOLD_BYTES + 1).toInt())
        val uri = FixtureProvider.install().add("ranged3.docx", big)
        val response = view(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .serve("/doc/file.docx", "bytes=99999999999-")!!
        assertThat(response.statusCode).isEqualTo(200)
    }

    /**
     * A provider that dies mid-document gets a 404 rather than an exception
     * thrown inside the renderer, which the page reports as a readable error.
     */
    @Test
    fun aProviderThatFailsIsAnsweredWithNotFound() {
        val controller = view(FixtureProvider.uriFor(FixtureProvider.BROKEN), "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        val response = controller.serve("/doc/file.docx")!!
        assertThat(response.statusCode).isEqualTo(404)
    }

    /** A folder, docs, holding one Word document, as a tree the reader added. */
    private fun docsFolder(): Uri {
        FakeDocumentsProvider.install()
            .folder(
                "docs", "docs",
                ChildDoc("docs/report.docx", "report.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 0, 0),
            )
            .contents("docs/report.docx", Fixtures.bytes("report.docx"))
        return FakeDocumentsProvider.treeUri("docs")
    }

    /** [docId] opened from the folder list, which is how Gander opens a file in [tree]. */
    private fun openedFrom(tree: Uri, docId: String, listedIn: String? = null): ActivityController<ViewerActivity> = start(
        Intent()
            .setComponent(ComponentName(context, ViewerActivity.INTERNAL_VIEWER))
            .setData(DocumentsContract.buildDocumentUriUsingTree(tree, docId))
            .putExtra(ViewerActivity.EXTRA_FOLDER, listedIn)
    )

    /** Everything that is not the document comes from the bundled assets. */
    @Test
    fun assetRequestsAreServedFromTheApk() {
        val response = open("report.docx").serve("/assets/viewer/app.js")
        assertThat(response).isNotNull()
        assertThat(response!!.data.readBytes().decodeToString()).contains("vwDocUrl")
    }

    /**
     * The pages name the policy themselves, and the header says it again on every asset
     * the interceptor serves, scripts included.
     */
    @Test
    fun everyAssetIsServedUnderTheViewerPolicy() {
        val controller = open("report.docx")
        listOf(
            "/assets/viewer/docx.html",
            "/assets/viewer/app.js",
            "/assets/viewer/xlsx.html",
        ).forEach { path ->
            val policy = controller.serve(path)!!.responseHeaders["Content-Security-Policy"]
            assertWithMessage(path).that(policy).isEqualTo(ViewerPolicy.CSP)
        }
    }

    /**
     * The document is on the pages' own host, which the policy trusts for scripts, so it is
     * marked as never to be read as anything but the type it is served as, whole or in part.
     */
    @Test
    fun theDocumentIsNeverTakenForAScript() {
        assertThat(open("report.docx").serve("/doc/file.docx")!!.responseHeaders["X-Content-Type-Options"])
            .isEqualTo("nosniff")

        val big = Fixtures.sized("sniffed.docx", (RANGE_THRESHOLD_BYTES + 512).toInt())
        val ranged = view(FixtureProvider.install().add("sniffed.docx", big), "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .serve("/doc/file.docx", "bytes=0-99")!!
        assertThat(ranged.statusCode).isEqualTo(206)
        assertThat(ranged.responseHeaders["X-Content-Type-Options"]).isEqualTo("nosniff")
    }

    // ---------------------------------------------------------------
    // The boundary around the page
    // ---------------------------------------------------------------

    /**
     * A document is untrusted content, and this is the wall around it. The
     * page may load nothing but the assets host: no CDN, no tracking pixel,
     * no link a crafted document talks the renderer into following.
     */
    @Test
    fun thePageMayNotNavigateAnywhereButTheAssetHost() {
        val web = open("report.docx").webView()!!
        listOf(
            "https://example.com/",
            "http://appassets.androidplatform.net.example.com/",
            "file:///etc/hosts",
            "content://io.github.anson29liu.ganderoffice.fileprovider/cache/x",
        ).forEach { url ->
            val blocked = web.webViewClient.shouldOverrideUrlLoading(
                web, Request(Uri.parse(url), emptyMap())
            )
            assertThat("$url blocked: $blocked").isEqualTo("$url blocked: true")
        }
    }

    /**
     * A link the reader taps to a website is stopped like any other, and its whole address
     * offered to them, issue #91. Open hands it to the browser, Copy puts it on the clipboard,
     * and a second tap while the box is up does not stack another.
     */
    @Test
    fun aTappedLinkToAWebsiteIsOfferedWithItsWholeAddress() {
        val viewer = open("report.docx")
        val web = viewer.webView()!!
        val address = "https://example.com/ferry?day=1"
        fun tap() = web.webViewClient.shouldOverrideUrlLoading(web, Request(Uri.parse(address), emptyMap(), tapped = true))

        assertThat(tap()).isTrue()
        shadowOf(Looper.getMainLooper()).idle()
        val box = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        assertThat(box.isShowing).isTrue()
        assertThat(box.findViewById<TextView>(android.R.id.message)!!.text.toString()).isEqualTo(address)
        assertThat(tap()).isTrue()
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(ShadowDialog.getLatestDialog()).isSameInstanceAs(box)

        box.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo(address)

        tap()
        shadowOf(Looper.getMainLooper()).idle()
        val again = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        again.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val started = shadowOf(viewer.get()).nextStartedActivity
        assertThat(started.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(started.data.toString()).isEqualTo(address)
        assertThat(started.categories).contains(Intent.CATEGORY_BROWSABLE)
    }

    /** What the page asks for on its own, with no tap, is stopped and offered to nobody. */
    @Test
    fun aLinkFollowedWithoutATapIsOfferedToNobody() {
        val viewer = open("report.docx")
        val web = viewer.webView()!!
        val before = ShadowDialog.getLatestDialog()
        val blocked = web.webViewClient.shouldOverrideUrlLoading(
            web, Request(Uri.parse("https://example.com/"), emptyMap(), tapped = false, mainFrame = true)
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(blocked).isTrue()
        assertThat(ShadowDialog.getLatestDialog()).isSameInstanceAs(before)
        assertThat(shadowOf(viewer.get()).nextStartedActivity).isNull()
    }

    @Test
    fun theAssetHostItselfIsAllowedThrough() {
        val web = open("report.docx").webView()!!
        val blocked = web.webViewClient.shouldOverrideUrlLoading(
            web, Request(Uri.parse("https://appassets.androidplatform.net/assets/viewer/docx.html"), emptyMap())
        )
        assertThat(blocked).isFalse()
    }

    @Test
    fun theWebViewReachesNeitherTheFilesystemNorTheProviders() {
        val settings = open("report.docx").webView()!!.settings
        assertThat(settings.allowFileAccess).isFalse()
        assertThat(settings.allowContentAccess).isFalse()
        @Suppress("DEPRECATION")
        assertThat(settings.allowFileAccessFromFileURLs).isFalse()
        @Suppress("DEPRECATION")
        assertThat(settings.allowUniversalAccessFromFileURLs).isFalse()
        assertThat(settings.mixedContentMode)
            .isEqualTo(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW)
    }

    /**
     * The INTERNET permission this fork carries is for the manual update check alone, and
     * no page may use it: nothing a page asks for is handed to the network stack at all,
     * so the document's offline guarantee does not rest on the permission. A null here
     * would mean "go and fetch it".
     */
    @Test
    fun anythingThePageAsksForThatGanderDoesNotServeIsAnsweredWithNotFound() {
        val controller = open("report.docx")
        listOf(
            "https://example.com/pixel.png",
            "http://example.com/",
            "https://appassets.androidplatform.net.example.com/assets/viewer/app.js",
            "http://appassets.androidplatform.net/assets/viewer/app.js",
            "http://appassets.androidplatform.net/doc/file.docx",
            "https://appassets.androidplatform.net/elsewhere",
        ).forEach { url ->
            val status = controller.request(url)?.statusCode
            assertThat("$url answered $status").isEqualTo("$url answered 404")
        }
    }

    private fun ActivityController<ViewerActivity>.request(url: String): WebResourceResponse? {
        val web = webView()!!
        return web.webViewClient.shouldInterceptRequest(web, Request(Uri.parse(url), emptyMap()))
    }

    /** Bytes the page already holds, which never leave it. */
    @Test
    fun dataUrlsAreLeftToThePage() {
        assertThat(open("report.docx").request("data:image/png;base64,iVBORw0KGgo=")).isNull()
    }

    /**
     * On the asset host, only Gander's own pages. The document itself is on that host
     * too, at /doc/, and opened as a page it would be rendered as whatever its type says
     * instead of by the viewer that makes it safe to look at.
     */
    @Test
    fun theOnlyPagesThePageMayNavigateToAreGandersOwn() {
        val web = open("report.docx").webView()!!
        listOf(
            "https://appassets.androidplatform.net/doc/file.docx",
            "https://appassets.androidplatform.net/assets/licences.md",
            "https://appassets.androidplatform.net/assets/viewer/app.js",
            "https://appassets.androidplatform.net/assets/viewer/../../doc/file.html",
            "http://appassets.androidplatform.net/assets/viewer/docx.html",
        ).forEach { url ->
            val blocked = web.webViewClient.shouldOverrideUrlLoading(
                web, Request(Uri.parse(url), emptyMap())
            )
            assertThat("$url blocked: $blocked").isEqualTo("$url blocked: true")
        }
    }

    /**
     * Neither is anything Gander uses, and on a page showing an untrusted document both
     * are only a place for a document's script to leave something for the next one.
     */
    @Test
    fun thePageKeepsNeitherDomStorageNorCookies() {
        val web = open("report.docx").webView()!!
        assertThat(web.settings.domStorageEnabled).isFalse()
        assertThat(CookieManager.getInstance().acceptCookie()).isFalse()
    }

    // ---------------------------------------------------------------
    // How a file arrives
    // ---------------------------------------------------------------

    /**
     * FileProvider keeps the folders it covers in a static map, read from the first test's cache,
     * and Robolectric gives every test a cache of its own: forgotten, so this test's are read.
     */
    private fun forgetFileProviderRoots() {
        val roots = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (roots.get(null) as MutableMap<*, *>).clear()
    }

    /**
     * Nothing else in the cache can be handed to another app through the FileProvider:
     * only the shared folder (and the updates folder, for the installer) is covered.
     */
    @Test
    fun theFileProviderReachesOnlyTheFilesTheViewerShares() {
        forgetFileProviderRoots()
        val authority = "${context.packageName}.fileprovider"
        val page = File(ViewerActivity.shareableDir(context), "Open source licences.md").apply { writeText("x") }
        assertThat(FileProvider.getUriForFile(context, authority, page)).isNotNull()
        val thumb = File(context.cacheDir, "elsewhere/x.png").apply { parentFile!!.mkdirs(); writeText("x") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, authority, thumb)
        }
    }

    @Test
    fun aSharedFileArrivesThroughExtraStream() {
        val intent = Intent(context, ViewerActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .putExtra(Intent.EXTRA_STREAM, FixtureProvider.uriFor("report.docx"))
        val controller = start(intent)
        assertThat(controller.loadedUrl()).contains("viewer/docx.html")
    }

    /** The path extra, which only the bundled licence viewer uses, from inside Gander. */
    @Test
    fun aPlainPathFromGanderIsOpenedAsAFile() {
        val intent = Intent()
            .setClassName(context, ViewerActivity.INTERNAL_VIEWER)
            .putExtra(ViewerActivity.EXTRA_PATH, Fixtures.file("report.docx").absolutePath)
        val controller = start(intent)
        assertThat(controller.loadedUrl()).contains("viewer/docx.html")
    }

    /**
     * A path is read with Gander's access, not the sender's, and without a storage permission
     * the only paths that reaches are Gander's own: the Recents file, say, or /dev/zero, which
     * never ends. So another app naming one, by the extra or as a file:// URI, gets nothing.
     */
    @Test
    fun anotherAppCannotHaveGanderOpenAPath() {
        val recents = File(context.dataDir, "shared_prefs/recents.xml")
        listOf(
            Intent(context, ViewerActivity::class.java)
                .putExtra(ViewerActivity.EXTRA_PATH, recents.absolutePath),
            Intent(context, ViewerActivity::class.java)
                .putExtra(ViewerActivity.EXTRA_PATH, "/dev/zero"),
            Intent(context, ViewerActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(recents), "text/xml"),
            Intent(context, ViewerActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///dev/zero")),
        ).forEach { intent ->
            val activity = closing.build(ViewerActivity::class.java, intent).setup().get()
            assertWithMessage(intent.toUri(0)).that(activity.isFinishing).isTrue()
        }
    }

    /**
     * Nor one of Gander's own content URIs, which read with Gander's access too: the
     * FileProvider covers part of the cache. By the authority Android finds the provider
     * with, so the 0@ spelling of the same one is refused as well, and so is 0%40, whose
     * host is not the provider's.
     */
    @Test
    fun anotherAppCannotHaveGanderOpenItsOwnProviders() {
        val own = "${context.packageName}.fileprovider"
        listOf(
            "content://$own/shared/0.docx",
            "content://0@$own/shared/0.docx",
            "content://0%40$own/shared/0.docx",
            "content://${own.uppercase()}/shared/0.docx",
            "content://${context.packageName}/anything",
        ).forEach { url ->
            val activity = view(Uri.parse(url), "application/vnd.openxmlformats-officedocument.wordprocessingml.document").get()
            assertWithMessage(url).that(activity.isFinishing).isTrue()
        }
    }

    /** Nothing to show is not a blank screen; it is not a screen at all. */
    @Test
    fun anIntentCarryingNothingClosesTheViewer() {
        val intent = Intent(context, ViewerActivity::class.java)
        val controller = start(intent)
        assertThat(controller.get().isFinishing).isTrue()
    }

    // ---------------------------------------------------------------
    // Recents, and state
    // ---------------------------------------------------------------

    @Test
    fun openingAPickedFileRemembersIt() {
        val uri = FixtureProvider.uriNamed("report.docx", "Alder Court.docx")
        viewFromGander(uri)
        assertThat(Recents.all(context).map { it.name }).containsExactly("Alder Court.docx")
    }

    /** A file in an added folder goes in under the folder's grant, which keeps it open (#82). */
    @Test
    fun openingAFileFromAnAddedFolderRemembersItWithoutAGrantOfItsOwn() {
        val tree = docsFolder()
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)

        openedFrom(tree, "docs/report.docx")

        val file = DocumentsContract.buildDocumentUriUsingTree(tree, "docs/report.docx")
        assertThat(Recents.all(context).map { it.uri to it.name }).containsExactly(file.toString() to "report.docx")
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).doesNotContain(file)
    }

    /**
     * Recents fills from Gander's own screens, which is where the picker is. Another app
     * offering a grant Gander could keep would otherwise put an entry there, under a name of
     * its own choosing, for the reader to tap later.
     */
    @Test
    fun aFileAnotherAppHandsOverIsNotRemembered() {
        val controller = view(FixtureProvider.uriNamed("report.docx", "Your statement.docx"))
        assertThat(controller.loadedUrl()).contains("viewer/docx.html")
        assertThat(Recents.all(context)).isEmpty()
    }

    /**
     * The save picker outlives the activity if Android reclaims the process
     * while it is open, and comes back with a destination but no source. The
     * source is kept in the bundle for exactly that.
     */
    @Test
    fun theSaveDestinationSurvivesTheProcessGoingAway() {
        val controller = open("report.docx")
        controller.get()
            .findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .menu.performIdentifierAction(R.id.action_save_copy, 0)

        val state = android.os.Bundle()
        controller.saveInstanceState(state)

        assertThat(state.getString("copy_source")).contains("report.docx")
    }

    /** Waits out a copy [activity] is saving. */
    private fun waitForCopy(activity: ViewerActivity) {
        waitUntil { !activity.copier.saving }
        assertThat(activity.copier.saving).isFalse()
    }

    /** The copy is the whole file, and the bar goes once it has been written. */
    @Test
    fun aSavedCopyIsTheWholeFile() {
        val activity = open("report.docx").get()
        val disk = DiskDocumentsProvider.install()

        activity.copier.copy(FixtureProvider.uriFor("report.docx"), disk.put("copy.docx"))
        waitForCopy(activity)

        assertThat(disk.bytes("copy.docx")).isEqualTo(Fixtures.bytes("report.docx"))
        assertThat(activity.findViewById<LinearProgressIndicator>(R.id.saveProgress).visibility)
            .isEqualTo(android.view.View.GONE)
        assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo(context.getString(R.string.save_copy_done))
    }

    /**
     * The copy's length is asked off the main thread too, since a provider may have to fetch
     * the file first. The bar spins until the length is known, then counts.
     */
    @Test
    fun aProviderSlowToSayHowLongAFileIsDoesNotHoldTheViewerUpWhileSaving() {
        val activity = open("report.docx").get()
        val disk = DiskDocumentsProvider.install()
        val bar = activity.findViewById<LinearProgressIndicator>(R.id.saveProgress)
        FixtureProvider.gate = java.util.concurrent.CountDownLatch(1)
        // Handed over in fifteen seconds whatever happens, so a save that waits for it on the
        // main thread comes back late rather than never
        Thread { Thread.sleep(15_000); FixtureProvider.gate.countDown() }.apply { isDaemon = true }.start()
        try {
            val started = System.nanoTime()
            activity.copier.copy(FixtureProvider.uriFor(FixtureProvider.SLOW), disk.put("copy.docx"))
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertWithMessage("the save waited for the provider on the main thread")
                .that(tookMs).isLessThan(10_000L)
            assertThat(bar.visibility).isEqualTo(android.view.View.VISIBLE)
            assertThat(bar.isIndeterminate).isTrue()

            FixtureProvider.gate.countDown()
            waitForCopy(activity)
            assertThat(disk.bytes("copy.docx")).isEqualTo(Fixtures.bytes("report.docx"))
            assertThat(bar.isIndeterminate).isFalse()
        } finally {
            FixtureProvider.gate.countDown()
        }
    }

    /** The bar goes with the last of two copies being written at once, not the first to be done. */
    @Test
    fun theBarStaysWhileAnotherCopyIsStillBeingSaved() {
        val activity = open("report.docx").get()
        val disk = DiskDocumentsProvider.install()
        val bar = activity.findViewById<LinearProgressIndicator>(R.id.saveProgress)
        FixtureProvider.gate = java.util.concurrent.CountDownLatch(1)
        try {
            activity.copier.copy(FixtureProvider.uriFor(FixtureProvider.SLOW), disk.put("slow.docx"))
            activity.copier.copy(FixtureProvider.uriFor("report.docx"), disk.put("quick.docx"))
            waitUntil { ShadowToast.shownToastCount() > 0 }
            assertThat(disk.bytes("quick.docx")).isEqualTo(Fixtures.bytes("report.docx"))
            assertThat(activity.copier.saving).isTrue()
            assertThat(bar.visibility).isEqualTo(android.view.View.VISIBLE)
            // The slow one's own, whose length its provider hasn't given yet
            assertThat(bar.isIndeterminate).isTrue()
        } finally {
            FixtureProvider.gate.countDown()
        }
        waitForCopy(activity)
        assertThat(bar.visibility).isEqualTo(android.view.View.GONE)
    }

    /** Picked on the save screen, the open file is left as it is, and the reader is told why. */
    @Test
    fun aCopyOntoTheOpenFileIsRefused() {
        val activity = open("report.docx").get()
        val disk = DiskDocumentsProvider.install()
        val docx = Fixtures.bytes("report.docx")
        val open = disk.put("report.docx", docx)

        activity.copier.copy(open, open)
        waitForCopy(activity)

        assertThat(disk.bytes("report.docx")).isEqualTo(docx)
        assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo(context.getString(R.string.save_copy_taken))
    }

    @Test
    fun leavingTheViewerTakesTheWebViewWithIt() {
        val controller = open("report.docx")
        val web = controller.webView()!!
        controller.pause().stop().destroy()
        assertThat(shadowOf(web).wasDestroyCalled()).isTrue()
    }

    /** The page is told the document's length on its URL whenever the provider says. */
    @Test
    fun thePageIsToldTheLengthOnlyWhenTheProviderKnowsIt() {
        val docx = Fixtures.bytes("report.docx")
        assertThat(open("report.docx").loadedUrl()).contains("&length=${docx.size}&")
    }

    @Test
    fun aWordDocumentOpensAtThePageItWasLeftAt() {
        val uri = FixtureProvider.uriFor("report.docx")
        val length = Fixtures.file("report.docx").length()
        Positions.save(context, Positions.keyFor(context.contentResolver, uri, length)!! + ".docx", 4, 6)
        assertThat(view(uri).loadedUrl()).contains("&resume=4")
    }

    /**
     * A provider that has to fetch a file before it can hand it over, as a cloud one does,
     * answers when it has it. The reading position is looked up in the file's first bytes, so
     * that is done off the main thread, or a whole download could hold the viewer still.
     */
    @Test
    fun aProviderSlowToHandAWordDocumentOverDoesNotHoldTheViewerUp() {
        val uri = FixtureProvider.uriFor(FixtureProvider.SLOW)
        val length = Fixtures.file("report.docx").length()
        Positions.save(context, Positions.keyFor(context.contentResolver, uri, length)!! + ".docx", 3, 6)
        FixtureProvider.gate = java.util.concurrent.CountDownLatch(1)
        // Handed over in fifteen seconds whatever happens, so a viewer that waits for it on
        // the main thread comes back late rather than never
        Thread { Thread.sleep(15_000); FixtureProvider.gate.countDown() }.apply { isDaemon = true }.start()
        try {
            val intent = Intent(context, ViewerActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            val started = System.nanoTime()
            val controller = closing.build(ViewerActivity::class.java, intent).setup()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertWithMessage("the viewer waited for the provider on the main thread")
                .that(tookMs).isLessThan(10_000L)

            // And the page loads, at its page, once the provider answers
            FixtureProvider.gate.countDown()
            waitUntil { shadowOf(controller.webView()!!).lastLoadedUrl != null }
            assertThat(controller.loadedUrl()).contains("&resume=3")
        } finally {
            FixtureProvider.gate.countDown()
        }
    }
}
