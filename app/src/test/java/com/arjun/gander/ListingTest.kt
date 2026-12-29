package com.arjun.gander

import android.provider.DocumentsContract
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.pow
import org.junit.Test

/**
 * The home screen's badges and its folder ordering.
 *
 * The contrast assertions are the interesting half. Play's pre-launch report
 * runs an accessibility scan, and a badge that fails it is both a listing
 * problem and a real one for anybody reading in sunlight. The numbers in
 * Listing.kt's KDoc were measured; this recomputes them, so editing a colour
 * without checking is caught here rather than by Google.
 */
class ListingTest {

    private companion object {
        /** WCAG 2.1 relative luminance. */
        fun luminance(argb: Int): Double {
            fun channel(c: Int): Double {
                val s = c / 255.0
                return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel((argb shr 16) and 0xFF) +
                0.7152 * channel((argb shr 8) and 0xFF) +
                0.0722 * channel(argb and 0xFF)
        }

        /** Every badge label is white, so white is the only ratio that matters. */
        fun contrastWithWhite(argb: Int): Double = 1.05 / (luminance(argb) + 0.05)

        /** What WCAG AA asks of 12sp bold, which is what a badge label is. */
        const val AA = 4.5

        val ALL_BADGES: Map<String, Int> =
            (WELCOME_BADGES + FILE_BADGE).toMap() +
                mapOf("DIR" to DIR_COLOR, "ADD" to ADD_COLOR)
    }

    // ---------------------------------------------------------------
    // Contrast
    // ---------------------------------------------------------------

    @Test
    fun everyBadgeClearsWcagAaAgainstItsWhiteLabel() {
        ALL_BADGES.forEach { (label, color) ->
            val ratio = contrastWithWhite(color)
            assertThat("$label ${"%.2f".format(ratio)} >= $AA")
                .isEqualTo("$label ${"%.2f".format(ratio)} ${if (ratio >= AA) ">=" else "<"} $AA")
        }
    }

    /**
     * The figures Listing.kt's KDoc quotes, recomputed. If one of these moves,
     * the comment beside the palette is now describing a colour that is not
     * there any more.
     */
    @Test
    fun theMeasuredRatiosAreStillWhatTheCommentSays() {
        val documented = mapOf(
            "DOC" to 5.75, "XLS" to 5.13, "PPT" to 5.20, "FILE" to 4.65,
            "DIR" to 4.90, "ADD" to 6.54,
        )
        documented.forEach { (label, expected) ->
            assertThat(contrastWithWhite(ALL_BADGES.getValue(label)))
                .isWithin(0.01).of(expected)
        }
    }

    /** FILE is the tightest in the set, pinned so a shade either way is deliberate. */
    @Test
    fun fileIsTheTightestBadgeAndStillPasses() {
        val worst = ALL_BADGES.minBy { contrastWithWhite(it.value) }
        assertThat(worst.key).isEqualTo("FILE")
        assertThat(contrastWithWhite(worst.value)).isWithin(0.01).of(4.65)
        assertThat(contrastWithWhite(worst.value)).isAtLeast(AA)
    }

    // ---------------------------------------------------------------
    // badgeFor
    // ---------------------------------------------------------------

    @Test
    fun eachKindGetsItsOwnBadge() {
        val expected = mapOf(
            "report.docx" to DOC_BADGE,
            "legacy.doc" to DOC_BADGE,
            "budget.xlsx" to XLS_BADGE,
            "budget.xls" to XLS_BADGE,
            "deck.pptx" to PPT_BADGE,
            "survey.ppt" to PPT_BADGE,
            // Everything else, relatives included, is the fallback
            "lease.pdf" to FILE_BADGE,
            "notes.csv" to FILE_BADGE,
            "holiday.jpg" to FILE_BADGE,
            "readme.md" to FILE_BADGE,
            "photos.zip" to FILE_BADGE,
            "bracket.stl" to FILE_BADGE,
            "novel.epub" to FILE_BADGE,
        )
        expected.forEach { (name, badge) ->
            assertThat(badgeFor(name, null)).isEqualTo(badge)
        }
    }

    @Test
    fun anythingUnrecognisedFallsBackToFile() {
        assertThat(badgeFor("backup.rar", null)).isEqualTo(FILE_BADGE)
        assertThat(badgeFor("noextension", null)).isEqualTo(FILE_BADGE)
        assertThat(badgeFor("slides.key", null)).isEqualTo(FILE_BADGE)
    }

    @Test
    fun onlyTheOlderWordFormatSharesTheWordBadge() {
        assertThat(badgeFor("legacy.doc", null)).isEqualTo(DOC_BADGE)
        assertThat(badgeFor("minutes.rtf", null)).isEqualTo(FILE_BADGE)
        assertThat(badgeFor("letter.odt", null)).isEqualTo(FILE_BADGE)
    }

    /** The prose page draws an old PowerPoint file as an outline, but in the list it is slides. */
    @Test
    fun anOlderPowerPointFileHasTheSlidesBadge() {
        assertThat(badgeFor("survey.ppt", null)).isEqualTo(PPT_BADGE)
        assertThat(badgeFor("survey.pps", null)).isEqualTo(FILE_BADGE)
        assertThat(badgeFor("survey.pot", null)).isEqualTo(FILE_BADGE)
        assertThat(badgeFor("survey", "application/vnd.ms-powerpoint")).isEqualTo(PPT_BADGE)
    }

    @Test
    fun theExtensionIsReadWhateverItsCase() {
        assertThat(badgeFor("REPORT.DOCX", null)).isEqualTo(DOC_BADGE)
        assertThat(badgeFor("Budget.XLSX", null)).isEqualTo(XLS_BADGE)
    }

    /** The provider's MIME type is used when the name carries no extension. */
    @Test
    fun theMimeTypeAnswersWhenTheNameDoesNot() {
        assertThat(badgeFor("scan", "application/msword")).isEqualTo(DOC_BADGE)
        assertThat(badgeFor("sheet", "application/vnd.ms-excel")).isEqualTo(XLS_BADGE)
        assertThat(badgeFor("sheet", "text/csv")).isEqualTo(FILE_BADGE)
    }

    // ---------------------------------------------------------------
    // The welcome grid
    // ---------------------------------------------------------------

    @Test
    fun theWelcomeGridShowsThreeDistinctKinds() {
        assertThat(WELCOME_BADGES).hasSize(3)
        assertThat(WELCOME_BADGES.map { it.first }).containsNoDuplicates()
        assertThat(WELCOME_BADGES.map { it.second }).containsNoDuplicates()
    }

    /** FILE is what an unsupported file falls back to, and this grid is a list of what Gander opens. */
    @Test
    fun theWelcomeGridDoesNotAdvertiseTheFallback() {
        assertThat(WELCOME_BADGES).doesNotContain(FILE_BADGE)
        assertThat(WELCOME_BADGES.map { it.first }).doesNotContain("FILE")
    }

    /** Every tile is a badge some real Office file would actually get. */
    @Test
    fun everyWelcomeTileIsReachableFromSomeFile() {
        val reachable = listOf("a.docx", "a.xlsx", "a.pptx").map { badgeFor(it, null) }
        assertThat(reachable).containsExactlyElementsIn(WELCOME_BADGES)
    }

    // ---------------------------------------------------------------
    // orderChildren
    // ---------------------------------------------------------------

    private fun dir(name: String) = ChildDoc("id-$name", name, MIME_DIR, 0, 0)
    private fun file(name: String) = ChildDoc("id-$name", name, "application/msword", 10, 0)

    @Test
    fun directoriesComeBeforeFiles() {
        val (dirs, files) = orderChildren(
            listOf(file("zeta.pdf"), dir("Alpha"), file("alpha.pdf"), dir("Zeta"))
        )
        assertThat(dirs.map { it.name }).containsExactly("Alpha", "Zeta").inOrder()
        assertThat(files.map { it.name }).containsExactly("alpha.pdf", "zeta.pdf").inOrder()
    }

    @Test
    fun bothListsSortCaseInsensitively() {
        val (_, files) = orderChildren(
            listOf(file("banana.pdf"), file("Apple.pdf"), file("cherry.pdf"))
        )
        assertThat(files.map { it.name })
            .containsExactly("Apple.pdf", "banana.pdf", "cherry.pdf").inOrder()
    }

    @Test
    fun dotfilesAreHiddenFromBothLists() {
        val (dirs, files) = orderChildren(
            listOf(dir(".git"), dir("src"), file(".gitignore"), file("readme.md"))
        )
        assertThat(dirs.map { it.name }).containsExactly("src")
        assertThat(files.map { it.name }).containsExactly("readme.md")
    }

    @Test
    fun anEmptyFolderProducesTwoEmptyLists() {
        val (dirs, files) = orderChildren(emptyList())
        assertThat(dirs).isEmpty()
        assertThat(files).isEmpty()
    }

    /**
     * The directory MIME type is spelled out in Listing.kt so the ordering can
     * be tested off-device. It has to stay the one the framework uses.
     */
    @Test
    fun theDirectoryMimeTypeMatchesTheFrameworkConstant() {
        assertThat(MIME_DIR).isEqualTo(DocumentsContract.Document.MIME_TYPE_DIR)
    }

    private fun fileWith(name: String, size: Long, modified: Long) =
        ChildDoc("id-$name", name, "application/pdf", size, modified)

    @Test
    fun sortByNameDescending() {
        val (_, files) = orderChildren(
            listOf(file("Apple.pdf"), file("cherry.pdf"), file("banana.pdf")),
            sortOrder = Settings.SortOrder.NAME_ZA
        )
        assertThat(files.map { it.name })
            .containsExactly("cherry.pdf", "banana.pdf", "Apple.pdf").inOrder()
    }

    @Test
    fun sortByDateNewestAndOldest() {
        val f1 = fileWith("old.pdf", 100, 1000L)
        val f2 = fileWith("mid.pdf", 200, 2000L)
        val f3 = fileWith("new.pdf", 300, 3000L)

        val (_, newest) = orderChildren(
            listOf(f2, f3, f1),
            sortOrder = Settings.SortOrder.NEWEST
        )
        assertThat(newest.map { it.name }).containsExactly("new.pdf", "mid.pdf", "old.pdf").inOrder()

        val (_, oldest) = orderChildren(
            listOf(f2, f3, f1),
            sortOrder = Settings.SortOrder.OLDEST
        )
        assertThat(oldest.map { it.name }).containsExactly("old.pdf", "mid.pdf", "new.pdf").inOrder()
    }

    @Test
    fun sortBySizeLargestAndSmallest() {
        val f1 = fileWith("small.pdf", 100, 1000L)
        val f2 = fileWith("medium.pdf", 500, 1000L)
        val f3 = fileWith("large.pdf", 1000, 1000L)

        val (_, largest) = orderChildren(
            listOf(f2, f3, f1),
            sortOrder = Settings.SortOrder.LARGEST
        )
        assertThat(largest.map { it.name }).containsExactly("large.pdf", "medium.pdf", "small.pdf").inOrder()

        val (_, smallest) = orderChildren(
            listOf(f2, f3, f1),
            sortOrder = Settings.SortOrder.SMALLEST
        )
        assertThat(smallest.map { it.name }).containsExactly("small.pdf", "medium.pdf", "large.pdf").inOrder()
    }

    /** Every one of them is a tie where the provider gives no dates. */
    @Test
    fun aTieIsListedByNameWhicheverWayTheOrderRuns() {
        val children = listOf(dir("Beta"), dir("alpha"), file("c.pdf"), file("a.pdf"), file("B.pdf"))
        listOf(
            Settings.SortOrder.NEWEST, Settings.SortOrder.OLDEST,
            Settings.SortOrder.LARGEST, Settings.SortOrder.SMALLEST,
        ).forEach { order ->
            val (dirs, files) = orderChildren(children, order)
            assertWithMessage("$order").that((dirs + files).map { it.name })
                .containsExactly("alpha", "Beta", "a.pdf", "B.pdf", "c.pdf").inOrder()
        }
    }

    @Test
    fun sortByTypeGroupsByExtensionThenName() {
        val (_, files) = orderChildren(
            listOf(file("b.fb2"), file("README"), file("c.EPUB"), file("a.pdf"), file("a.epub"), file("A.fb2")),
            sortOrder = Settings.SortOrder.TYPE
        )
        // No extension first, then epub, fb2 and pdf, each by name, whatever the case of either
        assertThat(files.map { it.name })
            .containsExactly("README", "a.epub", "c.EPUB", "A.fb2", "b.fb2", "a.pdf").inOrder()
    }

    @Test
    fun directoriesStayAlphabeticalUnderType() {
        val (dirs, _) = orderChildren(listOf(dir("Zeta.d"), dir("Alpha.z")), sortOrder = Settings.SortOrder.TYPE)
        assertThat(dirs.map { it.name }).containsExactly("Alpha.z", "Zeta.d").inOrder()
    }

    @Test
    fun aSearchFindsANameWhateverItsCaseOrAccents() {
        assertThat(nameMatches("Résumé 2026.PDF", foldForSearch("resume"))).isTrue()
        assertThat(nameMatches("Ёлка.epub", foldForSearch("елка"))).isTrue()
        assertThat(nameMatches("Толстой - Война и мир (1869).fb2", foldForSearch("ВОЙНА"))).isTrue()
        assertThat(nameMatches("notes.txt", foldForSearch("Notes.T"))).isTrue()
        assertThat(nameMatches("notes.txt", foldForSearch("note s"))).isFalse()
        assertThat(nameMatches("notes.txt", foldForSearch(""))).isTrue()
    }

    @Test
    fun supportedFilterTypesCoversTheThreeOfficeFormats() {
        val expectedBadges = listOf("DOC", "XLS", "PPT")
        assertThat(SUPPORTED_FILTER_TYPES.map { it.badge }).containsExactlyElementsIn(expectedBadges).inOrder()
    }
}
