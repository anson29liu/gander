package com.arjun.gander

import android.annotation.SuppressLint
import android.text.InputType
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Where in the document the reader is: the readout at the foot of the screen, Go to page
 * and Contents, and the page or place kept for next time. The page says where it
 * is over the channel, and the viewer hands that on here.
 */
internal class PageReadout(
    private val activity: AppCompatActivity,
    private val nightChrome: NightChrome,
    private val channel: PageChannel,
    private val webView: () -> WebView?,
    private val searchOpen: () -> Boolean,
    private val dragging: () -> Boolean,
    private val touchExploration: () -> Boolean,
) {

    /**
     * Last page the document reported, and how many there are. Zero until it says, which under
     * Robolectric it never does, so tests set the count themselves.
     */
    var pageAt = 0

    var pageTotal = 0

    /** What a document's page or place is saved under; see [Positions]. Null for one that keeps neither. */
    var positionKey: String? = null

    /**
     * Where in a document that counts no pages the reader is ([FileKind.keepsSpot]);
     * see [Positions.Place]. Null until its page says.
     */
    var docPlace: Positions.Place? = null

    /** Whether the document keeps its place rather than a page: see [FileKind.keepsSpot]. */
    var spotKept = false

    /** A Word document's contents list, once its page has sent one. Empty for one with none. */
    var listedContents: List<ContentsEntry> = emptyList()

    /** The text zoom the WebView came with, which is the phone's own font size setting. */
    var phoneTextZoom = 100

    val indicator: TextView by lazy { activity.findViewById(R.id.pageIndicator) }

    val fader by lazy { AutoHide(indicator, View.GONE) }

    /** Bound once the toolbar exists, shown once the page has said how long the file is. */
    var goToPageItem: MenuItem? = null

    /** Contents, shown once a Word document has sent its list. */
    var contentsItem: MenuItem? = null

    /**
     * Put the page readout on screen, or keep it there.
     *
     * Called from two places that know different things. The page says which page is on
     * screen, over the port search already uses, and only when that number changes. The
     * WebView says that something scrolled at all, which is what decides the pill is
     * worth showing: scrolling within one tall page changes no page number, and a
     * readout that only appeared on crossing a boundary would be absent exactly when
     * somebody goes looking for it.
     *
     * A no-op until a paged document, a Word document, has said it is more than one
     * page long, since nothing else sets the total.
     */
    fun show() {
        if (pageTotal < 2 || searchOpen()) return
        // While the thumb has hold of it, where the pill sits and whether it is up at
        // all belong to the drag. The number is set where it changes, not here: this
        // runs once a frame for the length of a fling, and the text is the same on all
        // but the few frames that cross a page boundary.
        if (dragging()) return
        fader.show()
        restartIdle()
    }

    fun setText() {
        val pill = indicator
        // Description before text, as the search counter does it: anything already
        // reading this node has to find the spoken form in place by the time the
        // visible one changes under it.
        pill.contentDescription = activity.getString(
            R.string.page_indicator_spoken, pageAt, pageTotal
        )
        pill.text = activity.getString(R.string.page_indicator, pageAt, pageTotal)
    }

    fun restartIdle() {
        // A page readout does not fade under a screen reader: a view at zero alpha
        // cannot be reached by swipe navigation, and this is the only thing on screen
        // that knows where in the document the reader is. A percentage left over from
        // a drag is not worth keeping, so that still goes.
        if (!touchExploration() || pageTotal < 2) fader.restartIdle()
        else fader.cancelIdle()
    }

    /**
     * Contents is offered only where [showContentsList] would open: a document with
     * entries once it has said it has two pages or more. A Word document's list can
     * come before its first page count, and a tap then did nothing.
     */
    fun showContentsItem() {
        contentsItem?.isVisible = listedContents.isNotEmpty() && pageTotal >= 2
    }

    /**
     * The document's contents list, from the menu. See [ContentsList]. A Word
     * document's entries are pages, and the reader is on [pageAt].
     */
    fun showContentsList() {
        if (listedContents.isEmpty() || pageTotal < 2) return
        // Dark over a document in night mode, like Go to page
        ContentsList.show(nightChrome.dialogs, listedContents, pageAt, pageTotal) {
            channel.tell(PortCommand.contentsEntry(it))
        }
    }

    /**
     * Asks for a page number and goes there.
     *
     * A bare EditText rather than a TextInputLayout, which is used nowhere else here, so a
     * floating label would pull more of Material into the APK. setError is also what Android 16
     * names as the way to report a bad value, so the small answer is the accessible one too.
     */
    // The field starts with the page in the digits the number keyboard types, whatever the locale
    @SuppressLint("SetTextI18n")
    fun askForPage() {
        val total = pageTotal
        if (total < 2) return

        // Dark over a document in night mode, like the rest of the viewer. See NightChrome.
        val themed = nightChrome.dialogs
        val entry = EditText(themed).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = activity.getString(R.string.page_number)
            // A plain field comes out at 43dp, under the 48 Android asks of anything tapped
            minHeight = (48 * activity.resources.displayMetrics.density).toInt()
            setText(pageAt.toString())
            setSelection(text.length)
            requestFocus()
        }

        // The password box's insets, for its reason: see field_box_inset. With Material's own the
        // box could also come up short under the keyboard, Go and Cancel cut to a sliver.
        val inset = activity.resources.getDimensionPixelSize(R.dimen.field_box_inset)
        val dialog = DialogBuilder(themed)
            .setTitle(R.string.go_to_page)
            .setMessage(activity.getString(R.string.page_range, total))
            .setView(fieldHolder(themed, entry))
            .setBackgroundInsetTop(inset)
            .setBackgroundInsetBottom(inset)
            .setPositiveButton(R.string.go, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // ALWAYS_VISIBLE rather than VISIBLE: the weaker one leaves the keyboard down
        // until the field is tapped, and the only thing anybody opens this to do is type
        // a number into it.
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
        )
        dialog.show()

        // Bound after show() on purpose: the button a builder makes dismisses the dialog
        // before its listener runs, and a number outside the document has to be able to
        // say so without the box closing under the answer.
        val go = {
            val n = entry.text.toString().trim().toIntOrNull()
            if (n == null || n < 1 || n > total) {
                entry.error = activity.getString(R.string.page_out_of_range, total)
            } else {
                // Straight down the channel search uses. See InPageSearch.PortFinder for the shape.
                channel.tell(PortCommand.goToPage(n))
                dialog.dismiss()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { go() }
        entry.setOnEditorActionListener { _, _, _ -> go(); true }
    }

    /** The readout during a drag, where it always is, at the foot of the screen, rather than beside the thumb. */
    fun dragged(fraction: Float) {
        if (searchOpen()) return
        val pill = indicator
        if (pageTotal < 2) {
            // Nothing else knows how far into the document the reader is, so the
            // thumb says it rather than dragging blind.
            val percent = (fraction * 100f).toInt().coerceIn(0, 100)
            pill.contentDescription = activity.getString(R.string.scroll_position_spoken, percent)
            pill.text = activity.getString(R.string.scroll_position, percent)
        }
        fader.pin()
    }

    fun place(bottom: Int) {
        val params = indicator.layoutParams as ViewGroup.MarginLayoutParams
        if (params.bottomMargin == bottom) return
        params.bottomMargin = bottom
        indicator.layoutParams = params
    }

    // As the layout has them, before any room is kept for the phone's bars
    val base by lazy { (indicator.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin }

    /**
     * Keeps the page a Word document is on, or the place another Office document is
     * at, for the next time it is opened. See [Positions].
     *
     * On stop, rather than every time the readout changes, since a fling across three
     * hundred pages would otherwise be three hundred writes of a number of which only the
     * last matters. Stop arrives for Back, Home, a switch to another app and the screen
     * going off alike, and Android does not reclaim the process for memory before it. A
     * page that keeps a place works it out a moment after it stops moving, so one that
     * arrives after the stop is saved as it arrives.
     *
     * Nothing until the page has reported, so a document closed before it finished
     * opening keeps the page it had from last time.
     */
    fun save() {
        val key = positionKey ?: return
        // A document that counts no pages has only its place to keep, once its page has said it
        if (spotKept) {
            Positions.save(activity, key, 0, 0, docPlace ?: return)
            return
        }
        if (pageAt < 1 || pageTotal < 2) return
        Positions.save(activity, key, pageAt, pageTotal, docPlace)
    }
}
