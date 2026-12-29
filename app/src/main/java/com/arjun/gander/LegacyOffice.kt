package com.arjun.gander

import java.io.InputStream

/** How much of a file is read to tell what it is. */
private const val HEAD_BYTES = 8000

/** Space, tab, line feed and carriage return: the blank space prose.js steps over. */
private val BLANKS = setOf(0x20, 0x09, 0x0A, 0x0D)

/**
 * Which page a file bound for the prose page opens in, from its first bytes.
 *
 * Word can save a document as one XML file holding every part of a .docx, and some systems
 * hand those out named .doc. The prose page would take it for a flat OpenDocument and fail, so
 * it goes to the Word page, which zips it back up. A .ppt that is a zip is a .pptx under the
 * old name, which the prose page would take for an OpenDocument and fail on, so it goes to
 * the slides. Everything else goes to the prose page, which tells Word and PowerPoint
 * 97-2003 apart from the streams inside a compound file, and refuses anything under a
 * .doc or .ppt name that is not one: Rich Text or a flat OpenDocument wearing a .doc
 * name is turned away there, in words, since this fork is Office-only.
 */
internal fun wordFileOpensAs(stream: InputStream, ext: String): FileKind {
    val head = stream.head(HEAD_BYTES)
    return when {
        startsAsWordXmlPackage(head) -> FileKind.DOCX
        FileKind.isLegacyDeck(ext, null) && startsAsZip(head) -> FileKind.PPTX
        else -> FileKind.PROSE
    }
}

private fun startsAsZip(head: ByteArray): Boolean =
    head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
        head[2] == 3.toByte() && head[3] == 4.toByte()

/** The namespace a single-file Office package's root is in, which nothing else uses. */
private const val XML_PACKAGE_NS = "http://schemas.microsoft.com/office/2006/xmlPackage"

private fun startsAsWordXmlPackage(head: ByteArray): Boolean =
    startsAsProseText(head) && String(head, Charsets.UTF_8).contains(XML_PACKAGE_NS)

/**
 * Whether a file starts as Rich Text or a flat OpenDocument does, looked at as vwProseSniff in
 * prose.js looks: past a UTF-8 byte order mark and up to 64 bytes of blank space. The two must
 * agree, or a file this sends to the prose page would get its error instead.
 */
private fun startsAsProseText(head: ByteArray): Boolean {
    val utf8Mark = head.size >= 3 &&
        head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()
    var at = if (utf8Mark) 3 else 0
    while (at < 64 && at < head.size && head[at].toInt() in BLANKS) at++
    fun startsWith(text: String) =
        at + text.length <= head.size && text.indices.all { head[at + it] == text[it].code.toByte() }
    return startsWith("{\\rtf") || startsWith("<?xml") || startsWith("<office:document")
}
