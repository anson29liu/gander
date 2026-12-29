package com.arjun.gander

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import org.junit.Test

/**
 * Which page a .doc or .ppt opens in, from its first bytes. The name settles
 * that it is Office; the bytes settle which of the three renderers can read it.
 */
class LegacyOfficeTest {

    private fun opensAs(bytes: ByteArray, ext: String): FileKind =
        wordFileOpensAs(ByteArrayInputStream(bytes), ext)

    /**
     * Word's single-file XML under a .doc name goes to the Word page, which zips
     * it back up, since the prose page would take it for a flat OpenDocument
     * and fail.
     */
    @Test
    fun aWordXmlPackageOpensInTheWordPage() {
        val pkg = Fixtures.bytes("word-package.doc")
        assertThat(opensAs(pkg, "doc")).isEqualTo(FileKind.DOCX)
    }

    /** A .ppt that is really a zip is a .pptx under the old name. */
    @Test
    fun aZippedPptOpensAsSlides() {
        val pptx = Fixtures.bytes("deck.pptx")
        assertThat(opensAs(pptx, "ppt")).isEqualTo(FileKind.PPTX)
        // The same bytes under a .doc name are not a deck, and stay prose.
        assertThat(opensAs(pptx, "doc")).isEqualTo(FileKind.PROSE)
    }

    /**
     * Everything else keeps the prose page: Word and PowerPoint 97-2003, and a
     * .doc whose bytes are really Rich Text or a flat OpenDocument, as such
     * misnamed files commonly are. The entry point is still only .doc/.ppt;
     * .rtf and .odt themselves are not opened.
     */
    @Test
    fun otherLegacyFilesKeepTheProsePage() {
        assertThat(opensAs(Fixtures.bytes("legacy.doc"), "doc")).isEqualTo(FileKind.PROSE)
        assertThat(opensAs(Fixtures.bytes("outline.ppt"), "ppt")).isEqualTo(FileKind.PROSE)
        assertThat(opensAs(Fixtures.bytes("memo.rtf"), "doc")).isEqualTo(FileKind.PROSE)
        assertThat(
            opensAs("<?xml version=\"1.0\"?>\n<office:document/>".toByteArray(), "doc")
        ).isEqualTo(FileKind.PROSE)
        assertThat(opensAs(ByteArray(0), "doc")).isEqualTo(FileKind.PROSE)
    }
}
