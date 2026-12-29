package com.arjun.gander

import com.arjun.gander.FileKind.DOCX
import com.arjun.gander.FileKind.PPTX
import com.arjun.gander.FileKind.PROSE
import com.arjun.gander.FileKind.UNSUPPORTED
import com.arjun.gander.FileKind.XLSX
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * The Office-only format registry, pinned extension by extension.
 *
 * Gander Office opens Word, Excel and PowerPoint and nothing else. [EXPECTED] is
 * written out in full rather than derived from [FileKind], and [REFUSED] names
 * the formats upstream opened that this fork turns away, relatives included, so
 * widening the list again is a deliberate, reviewable change to this table.
 */
class FileKindTest {

    private companion object {
        val EXPECTED: Map<String, FileKind> = mapOf(
            "docx" to DOCX,
            "doc" to PROSE,
            "xlsx" to XLSX, "xls" to XLSX,
            "pptx" to PPTX,
            "ppt" to PROSE,
        )

        /** Everything else, including the Office relatives upstream opened. */
        val REFUSED = listOf(
            "pdf", "jpg", "jpeg", "png", "gif", "svg", "webp", "heic", "mp4", "mkv",
            "mp3", "m4a", "epub", "zip", "stl", "dxf", "md", "markdown", "html",
            "htm", "txt", "json", "xml", "csv", "odt", "ods", "rtf", "docm", "dotx",
            "dot", "xlsm", "xlsb", "xltx", "pptm", "ppsx", "potx", "pps", "pot",
            "apk", "jar", "xyz",
        )

        const val MIME_DOCX =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val MIME_XLSX =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val MIME_PPTX =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    }

    @Test
    fun everyOfficeExtensionRoutesToItsKind() {
        EXPECTED.forEach { (ext, kind) ->
            assertThat(FileKind.detect(ext, null)).isEqualTo(kind)
        }
    }

    @Test
    fun everyOtherExtensionIsUnsupported() {
        REFUSED.forEach { ext ->
            assertThat(FileKind.detect(ext, null)).isEqualTo(UNSUPPORTED)
        }
    }

    /**
     * About's File types page lists every extension in the table and no other in
     * its opening sections, so it can't leave a format out or name one Gander
     * Office turns away as if it opened it. The known-limits section after them
     * names refused relatives on purpose.
     */
    @Test
    fun theFileTypesPageListsEveryExtensionInTheTableAndNoOther() {
        val page = File("src/main/assets/file_types.md").readText()
            .substringBefore("### Known limits")
        val listed = Regex("""(?<![\w.])\.([a-z0-9]+)\b""").findAll(page)
            .map { it.groupValues[1] }.toSet()
        assertThat(listed).containsExactlyElementsIn(EXPECTED.keys)
    }

    @Test
    fun everyKindButUnsupportedIsReachableFromSomeExtension() {
        val unreachable = FileKind.entries.toSet() - EXPECTED.values.toSet()
        assertThat(unreachable).containsExactly(UNSUPPORTED)
    }

    /**
     * The extension is trusted over the MIME type: a wrong extension is refused
     * even when the type is an Office one, and an Office extension opens even
     * when a provider mislabels it.
     */
    @Test
    fun theExtensionBeatsTheMimeType() {
        assertThat(FileKind.detect("pdf", MIME_DOCX)).isEqualTo(UNSUPPORTED)
        assertThat(FileKind.detect("docx", "application/pdf")).isEqualTo(DOCX)
        assertThat(FileKind.detect("xlsx", "application/octet-stream")).isEqualTo(XLSX)
    }

    /** With no extension, exactly the six Office types route, whatever their case. */
    @Test
    fun onlyTheSixOfficeMimeTypesRouteWhenThereIsNoExtension() {
        val byMime = mapOf(
            MIME_DOCX to DOCX,
            "application/msword" to PROSE,
            MIME_XLSX to XLSX,
            "application/vnd.ms-excel" to XLSX,
            MIME_PPTX to PPTX,
            "application/vnd.ms-powerpoint" to PROSE,
        )
        byMime.forEach { (mime, kind) ->
            assertThat(FileKind.detect("", mime)).isEqualTo(kind)
            assertThat(FileKind.detect("", mime.uppercase())).isEqualTo(kind)
            assertThat(FileKind.detect("bin", mime)).isEqualTo(kind)
        }
        listOf(
            "application/pdf", "image/png", "video/mp4", "audio/mpeg", "text/plain",
            "text/html", "text/markdown", "text/csv", "application/rtf",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.ms-word.document.macroEnabled.12",
            "application/vnd.ms-excel.sheet.macroEnabled.12",
            "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
            "application/epub+zip", "application/zip", "model/stl",
            "application/dxf", "application/octet-stream",
        ).forEach { mime ->
            assertThat(FileKind.detect("", mime)).isEqualTo(UNSUPPORTED)
        }
    }

    @Test
    fun anythingElseIsUnsupported() {
        assertThat(FileKind.detect("", null)).isEqualTo(UNSUPPORTED)
        assertThat(FileKind.detect("", "")).isEqualTo(UNSUPPORTED)
    }

    /** A PowerPoint 97-2003 file, badged as slides though the prose page draws it. */
    @Test
    fun aLegacyDeckIsKnownByItsNameOrByItsTypeAlone() {
        assertThat(FileKind.isLegacyDeck("ppt", null)).isTrue()
        assertThat(FileKind.isLegacyDeck("", "application/vnd.ms-powerpoint")).isTrue()
        assertThat(FileKind.isLegacyDeck("", "Application/VND.MS-PowerPoint")).isTrue()
        // A Word file's name outranks the type, as it does in detect()
        assertThat(FileKind.isLegacyDeck("doc", "application/vnd.ms-powerpoint")).isFalse()
        assertThat(FileKind.isLegacyDeck("doc", null)).isFalse()
        assertThat(FileKind.isLegacyDeck("pptx", null)).isFalse()
        assertThat(FileKind.isLegacyDeck("pps", null)).isFalse()
    }

    /**
     * detect() lowercases the extension itself, so no caller has to remember
     * to: an uppercase .DOCX from a mail app routes like a lowercase one,
     * and an uppercase relative is still refused.
     */
    @Test
    fun detectLowercasesTheExtensionItself() {
        assertThat(FileKind.detect("DOCX", null)).isEqualTo(DOCX)
        assertThat(FileKind.detect("Doc", null)).isEqualTo(PROSE)
        assertThat(FileKind.detect("XLSX", null)).isEqualTo(XLSX)
        assertThat(FileKind.detect("PPTX", null)).isEqualTo(PPTX)
        assertThat(FileKind.detect("BIN", MIME_DOCX)).isEqualTo(DOCX)
        assertThat(FileKind.detect("PDF", MIME_DOCX)).isEqualTo(UNSUPPORTED)
        assertThat(FileKind.isLegacyDeck("PPT", null)).isTrue()
        assertThat(FileKind.isLegacyDeck("DOC", "application/vnd.ms-powerpoint")).isFalse()
    }

    @Test
    fun onlyWordIsPaged() {
        assertThat(FileKind.entries.filter { it.paged }).containsExactly(DOCX)
    }

    @Test
    fun wordAndSheetFilesTurnOverAtNight() {
        assertThat(FileKind.entries.filter { it.turnsOver })
            .containsExactly(DOCX, PROSE, XLSX)
    }

    @Test
    fun noOfficeKindSizesTextOrShowsAsText() {
        assertThat(FileKind.entries.filter { it.sizesText }).isEmpty()
        assertThat(FileKind.entries.filter { it.showsAsText }).isEmpty()
    }

    /**
     * Pages laid out wider than the phone and zoomed out to fit it. A sheet zooms
     * itself, so it is not among them.
     */
    @Test
    fun widePagesHaveTheAppsDoubleTap() {
        assertThat(FileKind.entries.filter { it.zoomedOnDoubleTap })
            .containsExactly(DOCX, PROSE, PPTX)
    }

    /**
     * The two halves of that double tap. A page whose kind the app zooms must turn
     * Chromium's own off, or both zoom, and no other page may, or its double tap
     * would do nothing.
     */
    @Test
    fun aPageTurnsChromiumsDoubleTapOffExactlyWhereTheAppZoomsItsOwn() {
        FileKind.entries.filter { it.page.isNotEmpty() }.forEach { kind ->
            val css = File("src/main/assets/viewer/${kind.page}").readText()
            val off = "html { touch-action: manipulation; }" in css
            assertThat("${kind.page} turns it off: $off")
                .isEqualTo("${kind.page} turns it off: ${kind.zoomedOnDoubleTap}")
        }
    }
}
