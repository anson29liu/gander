package com.arjun.gander

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.security.MessageDigest
import org.junit.Test

/**
 * The vendored viewer libraries, and the three places that describe them.
 *
 * Gander Office ships every renderer inside the APK and fetches none of them, so the
 * licence notice it displays and the provenance file in the repo are the whole
 * of its answer to "what is in this binary". Those two and the fetch script
 * are maintained by hand and have already drifted once, which is what this
 * catches.
 *
 * Unit tests run with the module directory as their working directory, so the
 * repository root is one level up.
 */
class VendoredLibsTest {

    private companion object {
        val REPO = File("..")
        val LIB = File(REPO, "app/src/main/assets/viewer/lib")

        val FETCH_SCRIPT = File(REPO, "scripts/fetch-viewer-libs.sh").readText()
        val VENDORED_MD = File(REPO, "docs/VENDORED.md").readText()
        val LICENCES_MD = File(REPO, "app/src/main/assets/licences.md").readText()

        /**
         * VENDORED.md's table as each file it lists, relative to the lib
         * directory, to the project named beside it.
         */
        val PROJECTS: Map<String, String> = VENDORED_MD.lines()
            .filter { it.startsWith("| `") }
            .flatMap { row ->
                val cells = row.split("|").map { it.trim() }
                Regex("`([^`]+)`").findAll(cells[1]).map { it.groupValues[1] to cells[2] }.toList()
            }
            .toMap()

        /**
         * The files the Word floor in WebViewFloor.kt was measured on, as
         * `shasum -a 256 <file>` prints each from the lib directory.
         * docx-preview publishes no minimum, so that floor is a measurement,
         * and a measurement is of one file.
         */
        val FLOORS_MEASURED_ON = mapOf(
            "docx-preview.min.js" to "c4a133c65a112799e35b143c572dfff9e923a3bf39b5fd3b07a06aa0f8f530c2",
            "jszip3.min.js" to "acc7e41455a80765b5fd9c7ee1b8078a6d160bbbca455aeae854de65c947d59e",
        )
    }

    @Test
    fun theVendoredLibrariesAreAllPresent() {
        val expected = listOf(
            "jszip3.min.js", "docx-preview.min.js", "xlsx.full.min.js",
            "pptx/pptxjs.js", "pptx/filereader.js",
            "pptx/jquery.min.js", "pptx/jszip2.min.js", "pptx/d3.min.js",
            "pptx/nv.d3.min.js", "pptx/pptxjs.css", "pptx/nv.d3.min.css",
            "emf/browser.mjs", "emf/LICENSE", "emf/THIRD_PARTY_NOTICES",
        )
        expected.forEach { name ->
            val f = File(LIB, name)
            assertThat("$name exists=${f.exists()} bytes=${f.length() > 0}")
                .isEqualTo("$name exists=true bytes=true")
        }
    }

    /**
     * Every shipped library is named in both the provenance file and the
     * licence notice the app displays. Shipping a library the notice does not
     * mention is the licence problem; naming one that is not there is the
     * smaller half of the same drift.
     *
     * The notice names projects, not files, so each file is looked up in
     * VENDORED.md's table for the project it belongs to, and that project has
     * to be in a row of the notice's own table. The two documents word some
     * names differently, so a project counts as named when every word of it,
     * less VENDORED.md's notes in brackets or after a comma, is in one row.
     * Rows only, because the licence texts below them use the same words.
     */
    @Test
    fun everyShippedLibraryIsNamedInBothRecords() {
        val shipped = LIB.walkTopDown()
            .filter { it.isFile && it.extension in setOf("js", "mjs", "wasm") }
            .map { it.relativeTo(LIB).invariantSeparatorsPath }
            .toList()
        assertThat(shipped).isNotEmpty()
        shipped.forEach { path ->
            val name = path.substringAfterLast('/')
            assertThat("$name in VENDORED.md: ${VENDORED_MD.contains(name)}")
                .isEqualTo("$name in VENDORED.md: true")
        }

        val rows = LICENCES_MD.lines().filter { it.startsWith("|") }
        val unnamed = shipped.mapNotNull { path ->
            val project = PROJECTS[path] ?: return@mapNotNull "$path: no row in VENDORED.md"
            val words = project.substringBefore(" (").substringBefore(",").split(" ")
            val named = rows.any { row -> words.all { standalone(it).containsMatchIn(row) } }
            if (named) null else "$path: $project"
        }
        assertWithMessage("shipped but not named in licences.md").that(unnamed).isEmpty()
    }

    // ---------------------------------------------------------------
    // The files the Word floor was measured on
    // ---------------------------------------------------------------

    /**
     * docx.html loads docx-preview and JSZip, and the floor in WebViewFloor.kt
     * was measured on exactly these files. A refetch can hand over a library
     * that needs a newer engine than its floor says, and a reader on that
     * engine is back to an error naming a missing part instead of the card
     * that says why: issue #31.
     */
    @Test
    fun theWordFloorWasMeasuredOnTheseFiles() {
        FLOORS_MEASURED_ON.forEach { (name, measured) ->
            val digest = MessageDigest.getInstance("SHA-256").digest(File(LIB, name).readBytes())
            val fingerprint = digest.joinToString("") { "%02x".format(it) }
            assertWithMessage(
                "$name is not the file the floors in WebViewFloor.kt were measured on. Measure it " +
                    "as docs/VENDORED.md describes, set the floor from what that finds, then put " +
                    "the new fingerprint in FLOORS_MEASURED_ON",
            ).that(fingerprint).isEqualTo(measured)
        }
    }

    /**
     * Nothing in the shipped viewer may reach the network. Documents are read
     * offline and the CSP forbids it, so a stray CDN reference would fail in
     * the page and render wrong with nothing to say why.
     *
     * The lib directory is upstream code and is not searched: a minified
     * bundle mentions its own homepage in a banner comment. This covers the
     * hand-written pages, which are the ones a change could add a tag to.
     */
    @Test
    fun noHandWrittenViewerPageReferencesARemoteResource() {
        val viewer = File(REPO, "app/src/main/assets/viewer")
        val ours = viewer.listFiles { f -> f.isFile }.orEmpty()
        assertThat(ours).isNotEmpty()
        val remote = Regex("""(src|href)\s*=\s*["']https?://""", RegexOption.IGNORE_CASE)
        ours.forEach { page ->
            val hit = remote.find(page.readText())
            assertThat("${page.name}: ${hit?.value ?: "no remote reference"}")
                .isEqualTo("${page.name}: no remote reference")
        }
    }

    /** [word] where it is not part of a longer run of letters and digits, so D3 is not in NVD3. */
    private fun standalone(word: String) =
        Regex("""(?<![0-9A-Za-z])${Regex.escape(word)}(?![0-9A-Za-z])""")
}
