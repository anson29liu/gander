package com.arjun.gander

/**
 * Gander Office: what we know how to display, and which bundled HTML page renders it.
 *
 * This fork is Office-only. Word (.doc/.docx), Excel (.xls/.xlsx, including
 * password-protected workbooks) and PowerPoint (.ppt/.pptx) are the whole
 * list; every other kind the upstream app opened is unsupported here, by
 * extension and by MIME type alike, so no other format has an entry point.
 */
enum class FileKind(val page: String) {
    DOCX("docx.html"),

    /**
     * Word 97-2003 and PowerPoint 97-2003, read by Gander's own readers in one
     * page, which asks the file's first bytes which it is: both begin with the
     * same compound-file bytes and only their insides differ. A legacy deck is
     * drawn there as an outline of its slides' text and pictures.
     */
    PROSE("prose.html"),
    XLSX("xlsx.html"),
    PPTX("pptx.html"),
    UNSUPPORTED("unsupported.html");

    /** Counted in pages: its page says which one is on screen. */
    val paged: Boolean get() = this == DOCX

    /**
     * Reopens where the reader left it, without pages to count: its page says where it is
     * in its own measure (spot.js), and is handed that back when it opens again.
     */
    val keepsSpot: Boolean get() = this == PROSE || this == PPTX || this == XLSX

    /** Turns its pages over for night mode: a document or a sheet is paper. */
    val turnsOver: Boolean get() = this == DOCX || this == PROSE || this == XLSX

    /** No Office page is laid out as reflowing text, so none offers Text size. */
    val sizesText: Boolean get() = false

    /** Nothing here is shown as its own source text. */
    val showsAsText: Boolean get() = false

    /**
     * Has its double tap zoomed by [DoubleTapZoom], and its page turns the WebView's own off.
     * Not a sheet, whose page zooms itself, double taps included, so that its column letters
     * and frozen panes stay on screen at any size: see xlsx.js.
     */
    val zoomedOnDoubleTap: Boolean get() = this == DOCX || this == PROSE || this == PPTX

    companion object {
        private const val MIME_DOCX =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private const val MIME_XLSX =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private const val MIME_PPTX =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        private const val MIME_DOC = "application/msword"
        private const val MIME_XLS = "application/vnd.ms-excel"
        private const val MIME_PPT = "application/vnd.ms-powerpoint"

        /**
         * Whether a file bound for the prose page is a PowerPoint 97-2003 one, by its name, or
         * by its type when its name is not a prose format's. The file list badges it as slides.
         */
        fun isLegacyDeck(ext: String, mime: String?): Boolean =
            ext.lowercase().let { it == "ppt" || (it != "doc" && mime?.lowercase() == MIME_PPT) }

        /**
         * Where a file goes: by its extension, and failing that — no extension, or the
         * generic .bin a mail app gives a file whose name it lost — by the type its
         * provider gave. A name that says some other format is refused whatever type
         * arrives with it, so no other format has an entry point here. Extension and
         * type are both lowercased here, because both are case-insensitive and the
         * spellings that reach Gander differ; callers need not pre-lowercase.
         */
        fun detect(ext: String, mime: String?): FileKind =
            route(ext.lowercase(), mime?.lowercase())

        private fun route(ext: String, mime: String?): FileKind = when (ext) {
            "docx" -> DOCX
            "doc", "ppt" -> PROSE
            "xlsx", "xls" -> XLSX
            "pptx" -> PPTX
            "", "bin" -> when (mime) {
                MIME_DOCX -> DOCX
                MIME_DOC, MIME_PPT -> PROSE
                MIME_XLSX, MIME_XLS -> XLSX
                MIME_PPTX -> PPTX
                else -> UNSUPPORTED
            }
            else -> UNSUPPORTED
        }
    }
}
