package com.arjun.gander

import java.io.InputStream
import java.io.OutputStream

/**
 * How a file of this kind prints, or null if it doesn't.
 *
 * The paper documents print as the WebView draws them, with the print rules in their pages,
 * and so do slides, a slide to a sheet. A sheet on screen has no pages: what fits on paper
 * is set by print areas, page breaks and scaling the sheet keeps and the screen does not show.
 */
internal enum class PrintRoute { PAGE }

internal fun printRoute(kind: FileKind): PrintRoute? = when (kind) {
    FileKind.DOCX, FileKind.PROSE, FileKind.PPTX -> PrintRoute.PAGE
    FileKind.XLSX, FileKind.UNSUPPORTED -> null
}

/**
 * The name Android's print screen gives the job, and "Save as PDF" the file. Without the
 * extension, or a Word file would be saved as "letter.docx.pdf".
 */
internal fun printJobName(fileName: String): String =
    fileName.substringBeforeLast('.').ifBlank { fileName.ifBlank { "Document" } }

/**
 * Copies [from] into [to] until it ends or [cancelled] says to stop, and says whether it
 * got to the end.
 */
internal fun copyForPrint(from: InputStream, to: OutputStream, cancelled: () -> Boolean): Boolean {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        if (cancelled()) return false
        val read = from.read(buffer)
        if (read < 0) return true
        to.write(buffer, 0, read)
    }
}
