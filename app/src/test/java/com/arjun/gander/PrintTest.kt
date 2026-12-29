package com.arjun.gander

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Test

/** Print: which files print, what the job is called, and the byte copy behind it. */
class PrintTest {

    /** Word and slides print as pages; a sheet and the unsupported card do not. */
    @Test
    fun theDocumentsPrintAndNothingElse() {
        val printing = FileKind.entries.filter { printRoute(it) != null }
        assertThat(printing).containsExactly(FileKind.DOCX, FileKind.PROSE, FileKind.PPTX)
        for (page in printing) {
            assertThat(printRoute(page)).isEqualTo(PrintRoute.PAGE)
        }
        assertThat(printRoute(FileKind.XLSX)).isNull()
        assertThat(printRoute(FileKind.UNSUPPORTED)).isNull()
    }

    /** "Save as PDF" adds .pdf itself, so a Word file would otherwise come out as letter.docx.pdf. */
    @Test
    fun theJobIsNamedWithoutTheExtension() {
        assertThat(printJobName("letter.docx")).isEqualTo("letter")
        assertThat(printJobName("statement.2026.10.docx")).isEqualTo("statement.2026.10")
        assertThat(printJobName("README")).isEqualTo("README")
    }

    /** Android refuses a job with no name, so one is never empty. */
    @Test
    fun aNameThatIsOnlyAnExtensionIsKept() {
        assertThat(printJobName(".docx")).isEqualTo(".docx")
        assertThat(printJobName("")).isEqualTo("Document")
    }

    /** "Exactly as it is": every byte, in order, across many buffers' worth. */
    @Test
    fun aFileIsCopiedByteForByte() {
        val bytes = Random(45).nextBytes(1_000_003)
        val out = ByteArrayOutputStream()
        assertThat(copyForPrint(ByteArrayInputStream(bytes), out) { false }).isTrue()
        assertThat(out.toByteArray()).isEqualTo(bytes)
    }

    @Test
    fun aCancelledCopyStopsAndSaysSo() {
        val bytes = Random(45).nextBytes(1_000_003)
        val out = ByteArrayOutputStream()
        var asked = 0
        assertThat(copyForPrint(ByteArrayInputStream(bytes), out) { ++asked > 2 }).isFalse()
        assertThat(out.size()).isLessThan(bytes.size)
    }
}
