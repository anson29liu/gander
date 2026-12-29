package com.arjun.gander

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

/**
 * What the home screen shows for a file, and in what order.
 *
 * The badge palette lives here rather than inside MainActivity because three
 * things draw from it: a row, the welcome grid, and the accessibility label
 * that stands in for the grid. Two hardcoded copies of a palette drift the
 * first time one is edited.
 *
 * Gander Office opens Word, Excel and PowerPoint only, so there are three
 * badges and the welcome grid is the three of them in one row.
 */

/** Every colour clears 4.5:1 against its white label, which 12sp bold needs. */
internal val DOC_BADGE = "DOC" to 0xFF1565C0.toInt()
internal val XLS_BADGE = "XLS" to 0xFF2E7D32.toInt()
internal val PPT_BADGE = "PPT" to 0xFFB25000.toInt()

/** What an unsupported file falls back to. */
internal val FILE_BADGE = "FILE" to 0xFF607884.toInt()

/**
 * The three tiles of the welcome grid, in reading order.
 *
 * FILE is deliberately absent. It is what an unsupported file falls back to, and
 * this grid is a list of what Gander Office opens.
 */
internal val WELCOME_BADGES = listOf(DOC_BADGE, XLS_BADGE, PPT_BADGE)

internal val DIR_COLOR = 0xFF8A6D1F.toInt()

/**
 * The brand accent, and the one badge that is an action rather than a file type.
 *
 * Fixed rather than ?attr/colorPrimary, which is what it looks like it should be.
 * Material inverts primary for dark mode, to #FFB39E, and the label on every
 * badge is a hardcoded white in row_item.xml: a white "+" on that measured
 * 1.72:1, where a label needs 4.5:1.
 * Pinned to the light tone it stays 6.54:1 in both themes, and against the night
 * surface it sits at 2.83 against the DOC badge's 3.22, so it reads as a shape
 * exactly like its neighbours.
 */
internal val ADD_COLOR = 0xFFAF2D18.toInt()

/** The two or three letters, and the colour behind them, for a file. */
internal fun badgeFor(name: String, mime: String?): Pair<String, Int> {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (FileKind.detect(ext, mime)) {
        FileKind.PROSE -> if (FileKind.isLegacyDeck(ext, mime)) PPT_BADGE else DOC_BADGE
        FileKind.DOCX -> DOC_BADGE
        FileKind.XLSX -> XLS_BADGE
        FileKind.PPTX -> PPT_BADGE
        FileKind.UNSUPPORTED -> FILE_BADGE
    }
}

/** One entry of a folder, as the provider describes it. */
internal data class ChildDoc(
    val docId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val modified: Long
)

internal const val MIME_DIR = "vnd.android.document/directory"

/**
 * What [folder] holds, read through the grant on the tree [tree] belongs to, or null where its
 * provider can't say. The home screen lists a folder with this.
 */
internal fun childrenOf(resolver: ContentResolver, tree: Uri, folder: String): List<ChildDoc>? = runCatching {
    resolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder),
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        ),
        null, null, null
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                add(ChildDoc(c.getString(0), c.getString(1) ?: "?", c.getString(2) ?: "", c.getLong(3), c.getLong(4)))
            }
        }
    }
}.getOrNull()

/**
 * A folder listing split into directories and files, sorted according to [sortOrder].
 *
 * Directories first, because that is where a reader looking for somewhere else
 * to go will look. Dotfiles are dropped from both: nothing Gander opens is
 * hidden by convention, and a folder full of them reads as noise.
 *
 * Folders have no file size reported by the document provider, so size orders
 * keep directories alphabetically (A to Z), and so does Type, since a folder has none.
 *
 * sortedWith and not sortedBy, for the reason homeRows gives: the selector runs
 * on every comparison, so lowercase() there allocated some sixteen thousand
 * strings on a folder of fifteen hundred files rather than none.
 */
internal fun orderChildren(
    children: List<ChildDoc>,
    sortOrder: Settings.SortOrder = Settings.SortOrder.NAME_AZ
): Pair<List<ChildDoc>, List<ChildDoc>> {
    val visible = children.filterNot { it.name.startsWith(".") }
    val (dirs, files) = visible.partition { it.mime == MIME_DIR }

    val nameCmp = compareBy(String.CASE_INSENSITIVE_ORDER) { c: ChildDoc -> c.name }
    // Ties go by name, A to Z, whichever way the dates or sizes run
    val oldestCmp = compareBy<ChildDoc> { it.modified }.then(nameCmp)
    val newestCmp = compareByDescending<ChildDoc> { it.modified }.then(nameCmp)
    val smallestCmp = compareBy<ChildDoc> { it.size }.then(nameCmp)
    val largestCmp = compareByDescending<ChildDoc> { it.size }.then(nameCmp)
    // A name with no extension sorts first, under the empty string
    val typeCmp = compareBy(String.CASE_INSENSITIVE_ORDER) { c: ChildDoc -> c.name.substringAfterLast('.', "") }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    val dirComparator = when (sortOrder) {
        Settings.SortOrder.NAME_ZA -> nameCmp.reversed()
        Settings.SortOrder.NEWEST -> newestCmp
        Settings.SortOrder.OLDEST -> oldestCmp
        else -> nameCmp
    }

    val fileComparator = when (sortOrder) {
        Settings.SortOrder.NAME_AZ -> nameCmp
        Settings.SortOrder.NAME_ZA -> nameCmp.reversed()
        Settings.SortOrder.TYPE -> typeCmp
        Settings.SortOrder.NEWEST -> newestCmp
        Settings.SortOrder.OLDEST -> oldestCmp
        Settings.SortOrder.LARGEST -> largestCmp
        Settings.SortOrder.SMALLEST -> smallestCmp
    }

    return dirs.sortedWith(dirComparator) to files.sortedWith(fileComparator)
}

/**
 * Whether a name holds what was typed in a folder's search, issue #80.
 *
 * Case and accents are set aside on both sides, so "resume" finds "Résumé.docx" and "елка" finds
 * "Ёлка.docx": a name is typed from memory, often on a keyboard without the accented letter.
 * [query] is folded already, by [foldForSearch], since it is the same for every row.
 */
internal fun nameMatches(name: String, query: String): Boolean =
    query.isEmpty() || foldForSearch(name).contains(query)

/** Lower case, with the combining marks that a decomposition splits off taken away. */
internal fun foldForSearch(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .lowercase(java.util.Locale.ROOT)

private val COMBINING_MARKS = Regex("\\p{Mn}+")

internal data class SupportedFilterType(
    val badge: String,
    val color: Int,
    val labelRes: Int
)

internal val SUPPORTED_FILTER_TYPES = listOf(
    SupportedFilterType(DOC_BADGE.first, DOC_BADGE.second, R.string.filter_doc),
    SupportedFilterType(XLS_BADGE.first, XLS_BADGE.second, R.string.filter_xls),
    SupportedFilterType(PPT_BADGE.first, PPT_BADGE.second, R.string.filter_ppt),
)
