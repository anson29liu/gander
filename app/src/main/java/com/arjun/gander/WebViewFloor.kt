package com.arjun.gander

/**
 * Whether the WebView about to render a document is new enough for the library
 * that draws it, and what to tell the page when it is not.
 *
 * Split out of ViewerActivity because deciding this is string parsing against
 * a table of vendor quirks, and the quirks are the part worth testing. The
 * activity keeps only the two calls that ask Android what it is running.
 */

/**
 * Chromium major version docx-preview needs, which draws .docx files. Measured
 * rather than published, since upstream names no minimum: the bundle is full of
 * `??` and `?.`, so an older engine cannot even parse it, and Chromium 80 shipped
 * both. Nothing it calls at run time is newer.
 *
 * Measured with scripts/js-floor.mjs on the exact file VendoredLibsTest pins by
 * hash, as docs/VENDORED.md describes. Any other file fails that test until this
 * has been measured again.
 */
internal const val DOCX_PREVIEW_MIN_CHROMIUM_MAJOR = 80

/**
 * Chromium major version the find in page of find.js needs, which marks what it found with the
 * CSS Custom Highlight API: that arrived in 105. Unlike the three above it is not a floor below
 * which a document cannot open. Below it those pages keep Chromium's own find, which marks
 * matches itself but sees only what is in the DOM.
 */
internal const val HIGHLIGHT_MIN_CHROMIUM_MAJOR = 105

/**
 * Whether a page of this [kind] searches its own text, through find.js, on an engine of
 * [major], null when it could not be read. Only where the engine can mark what was found;
 * an unreadable version is taken as new enough, as the floor above takes it.
 */
internal fun searchesInPage(kind: FileKind, major: Int?): Boolean = when (kind) {
    FileKind.DOCX, FileKind.PROSE, FileKind.XLSX, FileKind.PPTX ->
        major == null || major >= HIGHLIGHT_MIN_CHROMIUM_MAJOR
    FileKind.UNSUPPORTED -> false
}

/**
 * The floor of whatever draws [kind], or null for a format with none. Every other
 * viewer's scripts parse as ES2015, and each of them opened its files on WebView 66.
 *
 * No else branch, so a format added later does not compile until someone has
 * decided whether the library drawing it has a floor.
 */
internal fun minChromiumMajor(kind: FileKind): Int? = when (kind) {
    FileKind.DOCX -> DOCX_PREVIEW_MIN_CHROMIUM_MAJOR
    // Gander's own readers: scripts/js-floor.mjs puts every prose-*.js at Chromium 51
    // or earlier, and they lean on nothing newer than JSZip does. xlsx.js checks for what
    // it calls that is newer, ResizeObserver and the Highlight API, and places with left
    // and right, not the logical properties of 87.
    FileKind.XLSX, FileKind.PPTX, FileKind.PROSE, FileKind.UNSUPPORTED -> null
}

/**
 * Below this, a parsed major is treated as unreadable rather than as ancient.
 * WebView only became updatable at Chromium 33, so a provider reporting
 * something like "1.0" is telling us it does not use Chromium version numbers,
 * not that it predates them, and refusing its PDFs would break a device that
 * works today.
 *
 * This is why the user agent is asked first. Huawei numbers its WebView 12.1.x,
 * 14.0.x, 15.0.x, so a genuinely old engine parsed to 15 from the package alone,
 * landed under this floor, and was waved through as unreadable. Reading Chrome/
 * out of the user agent gives the engine version whatever the vendor calls the
 * package, and a provider that reports neither is caught by
 * [LOCKED_WEBVIEW_PACKAGES] instead of by guessing.
 */
internal const val PLAUSIBLE_CHROMIUM_MAJOR = 30

/** The Chromium major in a WebView user agent, as in "Chrome/138.0.7204.179". */
internal val CHROME_TOKEN = Regex("""Chrome/(\d+)""")

/**
 * WebView providers that cannot be swapped for another one.
 *
 * On a Huawei device without Google services the provider is pinned to this
 * package: Chrome and Android System WebView are both rejected, because they are
 * signed against a certificate chain the device does not carry. The card must not
 * tell these users to update Android System WebView, since they cannot.
 */
internal val LOCKED_WEBVIEW_PACKAGES = setOf("com.huawei.webview")

/**
 * Chromium major version of the WebView that will render the page.
 *
 * The user agent is asked first, because its Chrome/ token is the engine version
 * whatever the provider calls its package, and a vendor scheme like Huawei's
 * "15.0.4.326" says nothing about the engine. [packageVersionName] gives the
 * provider package's own versionName, kept as a fallback for an engine whose
 * user agent carries no Chrome/ token at all. It is a function so the package is
 * only asked once the user agent has failed to answer: that lookup can throw, and
 * a throw must not cost a version the user agent already gave.
 *
 * Null when neither source answers, or when both are too low to be a Chromium
 * version. A null is treated as new enough: refusing files on a WebView that works
 * would be the worse mistake.
 */
internal fun chromiumMajor(userAgent: String?, packageVersionName: () -> String?): Int? {
    val fromUa = userAgent
        ?.let { CHROME_TOKEN.find(it) }
        ?.groupValues?.get(1)
        ?.toIntOrNull()
        ?.takeIf { it >= PLAUSIBLE_CHROMIUM_MAJOR }
    return fromUa ?: packageVersionName()
        ?.substringBefore('.')
        ?.toIntOrNull()
        ?.takeIf { it >= PLAUSIBLE_CHROMIUM_MAJOR }
}

/**
 * The parameters telling a viewer page its library cannot run here, and empty
 * otherwise, which includes every format without a floor.
 *
 * "&webview=<major>&needs=<floor>" when the engine is older than the format's
 * library supports. Both numbers are passed so each floor lives only in Kotlin
 * rather than being repeated as a literal inside a user-facing sentence in the page.
 * "&locked=1" is added when updating the WebView is not something the reader can
 * do, so the page can drop the advice to go and update it.
 */
internal fun webViewFloorParams(kind: FileKind, major: Int?, locked: Boolean): String {
    val floor = minChromiumMajor(kind) ?: return ""
    if (major == null || major >= floor) return ""
    return "&webview=$major&needs=$floor" + if (locked) "&locked=1" else ""
}
