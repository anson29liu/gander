package com.arjun.gander

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.InputStream

/** The host the viewer pages and the open document are served from, by Gander itself. */
internal const val ASSET_HOST = "appassets.androidplatform.net"

/**
 * Answers every request a viewer page makes for the document [uri] of type [mime]: the
 * document at /doc/, Gander's own pages and libraries from [assets] with the viewer's policy,
 * and an empty 404 for anything else on the web. It holds no views, since the WebView asks on
 * a thread of its own.
 *
 * This is the whole of the document's network story: the INTERNET permission the manual
 * update check needs is never used here, and an http/https request from a page is answered
 * with nothing rather than handed to the network stack.
 */
internal class DocumentServer(
    private val resolver: ContentResolver,
    private val assets: WebViewAssetLoader,
    private val uri: Uri,
    private val mime: String,
) {

    /** The document's length as its provider gave it, or -1; set before the page loads. */
    @Volatile
    var total = -1L

    fun respond(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        val ours = url.scheme == "https" && url.host == ASSET_HOST
        // The document is served here rather than through WebViewAssetLoader
        // because a PathHandler is only given the path, and answering range
        // requests needs the Range header off the request itself.
        if (ours && url.path?.startsWith("/doc/") == true) {
            return docResponse(request.requestHeaders["Range"], total)
        }
        return assets.shouldInterceptRequest(url)?.withViewerPolicy() ?: when (url.scheme) {
            // Anything else a page asks the network for is answered here, with
            // nothing, instead of being handed on to the network stack. The app
            // does hold the INTERNET permission now, for the manual update check
            // alone, so this interception is what keeps documents offline, and it
            // holds even for a request from script that should never have run.
            "http", "https" -> notFound()
            // data: is bytes the page already holds. file: and content: are
            // refused by allowFileAccess and allowContentAccess in ViewerActivity.
            else -> null
        }
    }

    /**
     * Serves the open document at /doc/<anything>, answering range requests.
     *
     * Told that ranges are available, a page can pull a large file in pieces as it
     * needs them instead of buffering all of it before drawing anything.
     *
     * A fresh stream per request: the page asks for many, and out of order.
     */
    private fun docResponse(range: String?, total: Long): WebResourceResponse {
        return try {
            // Only for a document too big to hold whole: see RANGE_THRESHOLD_BYTES.
            val rangeable = useRanges(total)
            val span = if (rangeable) range?.let { parseRange(it, total) } else null
            // The document is on the pages' own host, which ViewerPolicy trusts for
            // scripts and styles. nosniff means the browser will only run it as either
            // if its type says it is one, so markup that a renderer let slip cannot load
            // a crafted file as the script that script-src 'self' would otherwise allow.
            val nosniff = "X-Content-Type-Options" to "nosniff"
            if (span == null) {
                val headers = mutableMapOf(nosniff)
                if (rangeable) headers["Accept-Ranges"] = "bytes"
                if (total >= 0) headers["Content-Length"] = total.toString()
                WebResourceResponse(mime, null, 200, "OK", headers, resolver.openInputStream(uri))
            } else {
                val (start, end) = span
                WebResourceResponse(
                    mime, null, 206, "Partial Content",
                    mapOf(
                        nosniff,
                        "Accept-Ranges" to "bytes",
                        "Content-Range" to "bytes $start-$end/$total",
                        "Content-Length" to (end - start + 1).toString()
                    ),
                    slice(start, end)
                )
            }
        } catch (e: Exception) {
            notFound()
        }
    }

    /**
     * Exactly [start, end], seeking to the offset rather than reading up to it.
     *
     * Asked for as an asset descriptor, which is allowed to be a window onto a larger file,
     * rather than as a plain one, which is not: ContentResolver refuses openFileDescriptor
     * outright for a window. The range is counted from where the window starts, which is
     * zero for an ordinary file.
     */
    private fun slice(start: Long, end: Long): InputStream {
        val afd = resolver.openAssetFileDescriptor(uri, "r")
            ?: throw java.io.IOException("cannot open $uri")
        val stream = java.io.FileInputStream(afd.fileDescriptor)
        val from = afd.startOffset + start
        // Seekable for anything file backed; a pipe has to be read through instead
        runCatching { stream.channel.position(from) }
            .onFailure { runCatching { stream.skip(from) } }
        return LimitedInputStream(stream, end - start + 1, afd)
    }
}

/** See [ViewerPolicy]: the header carries the policy on every asset response. */
private fun WebResourceResponse.withViewerPolicy(): WebResourceResponse = apply {
    responseHeaders = responseHeaders.orEmpty() + ("Content-Security-Policy" to ViewerPolicy.CSP)
}

private fun notFound(): WebResourceResponse = WebResourceResponse(
    "text/plain", "utf-8", 404, "Not Found",
    null, ByteArrayInputStream(ByteArray(0))
)

/**
 * Gander's own pages, which is everything a viewer may navigate to: a link inside a
 * document may jump to a heading in
 * the page it is on. Nothing off this host is opened in the viewer. A link the reader
 * taps to a website, an email address or a phone number is offered to them instead, and
 * goes to another app only if they say Open: see addressToOffer. Nor the document at /doc/, the one
 * thing on the host that is not Gander's: opened as a page, a file would be rendered
 * as whatever its type says rather than by the viewer that makes it safe to look at.
 */
internal fun isViewerPage(url: Uri): Boolean {
    val path = url.path ?: return false
    return url.scheme == "https" && url.host == ASSET_HOST &&
        path.startsWith("/assets/viewer/") && path.endsWith(".html") && ".." !in path
}

/** Length in bytes, or -1 when the provider declines to say. */
internal fun documentLength(context: Context, uri: Uri): Long = runCatching {
    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
}.getOrNull()?.takeIf { it >= 0 } ?: -1L
