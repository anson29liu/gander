package com.arjun.gander

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/**
 * The manual update check, and the only code in Gander Office that touches the network.
 *
 * Nothing here runs on its own: the About dialog's "檢查更新（手動）" button is the one
 * caller, there is no background, boot or launch check, and a failure is reported to the
 * reader rather than retried. Documents are never involved; the only addresses fetched
 * are the fixed GitHub Releases endpoint below and the two asset URLs that endpoint
 * returns for the latest release of this fork.
 *
 * A release is only installed after its APK's SHA-256 matches the `.sha256` asset
 * published beside it, and after the downloaded archive is checked to be this app
 * at a newer versionCode, at the version the tag and asset name promised, and
 * signed with the same certificate as the installed copy (see
 * [checkArchiveIdentity] and [checkSigningFingerprints]). The `.sha256` file is
 * an integrity check only: whoever can publish a release can publish a matching
 * hash beside a replaced APK, so it says nothing about who published it. The
 * publisher check is the signing-certificate fingerprint comparison, backed by
 * the system installer's own signature rules. A mismatch deletes the download
 * and is an error, never a silent fallback to installing anyway.
 * Every address fetched, asset URLs and each redirect hop alike, must be HTTPS
 * on a GitHub host (see [checkUpdateUrl]); nothing else is ever contacted.
 */
object UpdateCheck {

    /** Fixed: the latest release of this fork, and nothing else is ever queried. */
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/anson29liu/gander/releases/latest"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_JSON_BYTES = 1_000_000
    private const val MAX_SHA_BYTES = 4_096
    private const val MAX_APK_BYTES = 200_000_000L
    private const val MAX_REDIRECTS = 5

    /** The only hosts an update may ever be fetched from, redirects included. */
    private val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
    )

    /** The one asset name a release may install from: GanderOffice-<version>.apk. */
    private val APK_NAME = Regex("""GanderOffice-[A-Za-z0-9][A-Za-z0-9._-]*\.apk""")

    /** A failure the reader is told about, in words, rather than a stack trace. */
    class UpdateException(message: String) : Exception(message)

    data class Release(
        val tag: String,
        val version: String,
        val name: String,
        val notes: String,
        val apkName: String,
        val apkUrl: String,
        val sha256Name: String,
        val sha256Url: String,
    )

    /**
     * The version a tag names: `office-v2.16-office.1`, `v2.16-office.1` and
     * `2.16-office.1` all mean `2.16-office.1`. Anything else is refused rather
     * than guessed at, because a wrong guess here installs the wrong thing.
     */
    fun versionOfTag(tag: String): String {
        var v = tag.trim()
        if (v.startsWith("office-")) v = v.removePrefix("office-")
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1)
        if (!v.matches(Regex("""[0-9]+(\.[0-9]+)*(-[A-Za-z]+\.[0-9]+)?"""))) {
            throw UpdateException("無法辨識的版本標籤：$tag")
        }
        return v
    }

    /**
     * Orders two versions segment by segment, numbers as numbers: 2.16-office.2 is
     * newer than 2.16-office.1, and 2.17 newer than 2.16-office.9. A plain release
     * (2.17) is newer than a suffixed one on the same numbers (2.17-office.1 is a
     * fork build of it, so the fork suffix only breaks ties within itself).
     */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): Pair<List<Int>, Pair<String, Int>?> {
            val base = v.substringBefore('-')
            val suffix = v.substringAfter('-', "")
            val nums = base.split('.').map {
                it.toIntOrNull() ?: throw UpdateException("無法辨識的版本：$v")
            }
            val tail = if (suffix.isEmpty()) {
                null
            } else {
                val word = suffix.substringBefore('.')
                val n = suffix.substringAfter('.', "").toIntOrNull()
                    ?: throw UpdateException("無法辨識的版本：$v")
                word to n
            }
            return nums to tail
        }
        val (an, at) = parts(a)
        val (bn, bt) = parts(b)
        for (i in 0 until maxOf(an.size, bn.size)) {
            val d = an.getOrElse(i) { 0 }.compareTo(bn.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        if (at == null && bt == null) return 0
        if (at == null) return 1
        if (bt == null) return -1
        val byWord = at.first.compareTo(bt.first)
        return if (byWord != 0) byWord else at.second.compareTo(bt.second)
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean =
        compareVersions(remoteVersion, currentVersion) > 0

    /**
     * Reads the Releases API answer. The tag must be exactly
     * `office-v<version>` and the assets must carry exactly one APK, named
     * exactly `GanderOffice-<version>.apk`, and exactly one checksum, named
     * exactly that APK's name plus `.sha256`. There is no fallback to any
     * other name: a second APK, a second or differently named `.sha256`, a
     * duplicate of either, or either one missing refuses the whole release,
     * so an ambiguous or mislabelled release can never be installed by
     * picking the least wrong asset. Every asset must first be complete —
     * an object whose `name` and `browser_download_url` are both non-empty
     * strings — because an incomplete asset silently ignored here could be
     * the second APK the uniqueness check exists to refuse. Both download
     * addresses must pass [checkUpdateUrl].
     */
    fun parseRelease(json: String): Release {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw UpdateException("更新伺服器回傳的資料無法解析。")
        }
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) throw UpdateException("更新資料缺少版本標籤。")
        val version = versionOfTag(tag)
        if (tag != "office-v$version") {
            throw UpdateException(
                "更新版本標籤（$tag）與版本（$version）不一致，已停止更新。" +
                    "標籤必須是 office-v$version。"
            )
        }
        val assets = root.optJSONArray("assets")
            ?: throw UpdateException("這個版本沒有附上安裝檔。")
        data class Asset(val name: String, val url: String)
        fun incomplete(): Nothing = throw UpdateException(
            "這個版本的更新資料有不完整的資產，已停止更新。"
        )
        val all = (0 until assets.length()).map { i ->
            val o = assets.optJSONObject(i) ?: incomplete()
            // Type-checked, not optString-coerced: a number or boolean where
            // a name belongs is malformed data, not a name.
            val name = (o.opt("name") as? String)?.trim().orEmpty()
            val url = (o.opt("browser_download_url") as? String)?.trim().orEmpty()
            if (name.isEmpty() || url.isEmpty()) incomplete()
            Asset(name, url)
        }
        val apkName = "GanderOffice-$version.apk"
        val apks = all.filter { it.name.lowercase().endsWith(".apk") }
        val apk = when {
            apks.size == 1 && apks.single().name == apkName -> apks.single()
            apks.isEmpty() ->
                throw UpdateException("這個版本沒有附上 $apkName 安裝檔，已停止更新。")
            apks.size > 1 ->
                throw UpdateException(
                    "這個版本附了多個 APK 安裝檔，無法確定要用哪一個，已停止更新。"
                )
            else ->
                throw UpdateException(
                    "這個版本的安裝檔名稱（${apks.single().name}）不是 $apkName，" +
                        "已停止更新。"
                )
        }
        val shaName = "$apkName.sha256"
        val shas = all.filter { it.name.lowercase().endsWith(".sha256") }
        val sha = when {
            shas.size == 1 && shas.single().name == shaName -> shas.single()
            shas.isEmpty() ->
                throw UpdateException(
                    "這個版本沒有附上 $shaName 校驗檔，已停止更新。"
                )
            shas.size > 1 ->
                throw UpdateException(
                    "這個版本附了多個 SHA-256 校驗檔，無法確定要用哪一個，已停止更新。"
                )
            else ->
                throw UpdateException(
                    "這個版本的 SHA-256 校驗檔名稱（${shas.single().name}）不是 " +
                        "$shaName，已停止更新。"
                )
        }
        listOf(apk, sha).forEach { checkUpdateUrl(it.url) }
        return Release(
            tag = tag,
            version = version,
            name = root.optString("name").trim().ifEmpty { tag },
            notes = root.optString("body").trim(),
            apkName = apk.name,
            apkUrl = apk.url,
            sha256Name = sha.name,
            sha256Url = sha.url,
        )
    }

    /** The hash out of a `.sha256` file: its first field, as `sha256sum` writes it. */
    fun parseSha256(text: String): String {
        val first = text.trim().split(Regex("""\s+""")).firstOrNull().orEmpty().lowercase()
        if (!first.matches(Regex("[0-9a-f]{64}"))) {
            throw UpdateException("SHA-256 校驗檔內容無法辨識，已停止更新。")
        }
        return first
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * An address the update flow may fetch: HTTPS, on a GitHub host, with no
     * userinfo and no port but the default. Scheme and host are compared
     * case-insensitively, as URL parsing already lowercases both. Applied to
     * the asset URLs a release names and again to every redirect hop, so a
     * release or a redirect cannot send the download anywhere else.
     */
    internal fun checkUpdateUrl(url: String) {
        val parsed = try {
            URL(url)
        } catch (e: Exception) {
            throw UpdateException("更新下載位址無法辨識，已停止更新。")
        }
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            throw UpdateException("更新下載位址不是 HTTPS，已停止更新。")
        }
        if (parsed.host.lowercase() !in ALLOWED_HOSTS) {
            throw UpdateException("更新下載位址不在 GitHub 網域，已停止更新。")
        }
        if (parsed.userInfo != null || (parsed.port != -1 && parsed.port != 443)) {
            throw UpdateException("更新下載位址異常，已停止更新。")
        }
    }

    /**
     * Where a downloaded APK may land: directly inside [dir], under the strict
     * GanderOffice-*.apk name and nothing else. A name carrying a path
     * separator, a backslash, "..", whitespace or any other character is
     * refused outright rather than cleaned into a different name, and the
     * canonical destination must still sit in the canonical [dir].
     */
    internal fun safeApkFile(dir: File, apkName: String): File {
        if (apkName.isEmpty() || ".." in apkName || !APK_NAME.matches(apkName)) {
            throw UpdateException("更新安裝檔檔名異常，已停止更新。")
        }
        val dest = File(dir, apkName)
        if (dest.canonicalFile.parentFile != dir.canonicalFile) {
            throw UpdateException("更新安裝檔路徑異常，已停止更新。")
        }
        return dest
    }

    /**
     * The downloaded archive must be this app, newer than the copy running:
     * the same package name, a versionCode above the current one, and a
     * versionName exactly the one the release tag and asset name promised
     * ([expectedVersion], which [parseRelease] has already tied to the tag
     * `office-v<version>`). The caller reads both sides with PackageManager
     * (getPackageArchiveInfo for the download) after the SHA-256 passes and
     * before the system installer sees the file; a refusal here deletes the
     * download.
     */
    internal fun checkArchiveIdentity(
        archivePackage: String?,
        archiveVersionCode: Long,
        archiveVersionName: String?,
        expectedVersion: String,
        ownPackage: String,
        ownVersionCode: Long,
    ) {
        if (archivePackage != ownPackage) {
            throw UpdateException(
                "下載的安裝檔不是 Gander Office（$archivePackage），已刪除並停止安裝。"
            )
        }
        if (archiveVersionName != expectedVersion) {
            throw UpdateException(
                "下載的安裝檔版本名稱（$archiveVersionName）與 Release 標籤版本" +
                    "（$expectedVersion）不一致，已刪除並停止安裝。"
            )
        }
        if (archiveVersionCode <= ownVersionCode) {
            throw UpdateException(
                "下載的安裝檔版本（$archiveVersionCode）不比目前版本（$ownVersionCode）新，" +
                    "已刪除並停止安裝。"
            )
        }
    }

    /**
     * The SHA-256 fingerprints of signing certificates, as hex, from their
     * encoded bytes. Empty or missing certificates contribute nothing, so a
     * package with no readable signer fingerprints to the empty set, which
     * [checkSigningFingerprints] refuses.
     */
    internal fun signingFingerprints(certificates: List<ByteArray?>?): Set<String> =
        certificates.orEmpty()
            .filterNotNull()
            .filter { it.isNotEmpty() }
            .map { sha256Hex(it) }
            .toSet()

    /**
     * The downloaded APK must be signed by exactly the certificate(s) that
     * signed the installed copy. This, not the `.sha256` asset (an integrity
     * check anyone publishing a release can recompute), is what ties an
     * update to the same publisher, with the system installer's signature
     * rules behind it. No readable signer on either side, or any difference
     * between the two sets, refuses the install; the caller deletes the
     * download. A debug build and a release build signed with different keys
     * therefore cannot update over each other through this flow.
     */
    internal fun checkSigningFingerprints(
        ownFingerprints: Set<String>,
        archiveFingerprints: Set<String>,
    ) {
        if (ownFingerprints.isEmpty() || archiveFingerprints.isEmpty()) {
            throw UpdateException(
                "讀不到安裝檔或目前 App 的簽章憑證，無法確認發布者，" +
                    "已刪除下載檔並停止安裝。"
            )
        }
        if (ownFingerprints != archiveFingerprints) {
            throw UpdateException(
                "下載的安裝檔簽章憑證與目前安裝的 Gander Office 不符，" +
                    "無法確認是同一發布者，已刪除下載檔並停止安裝。"
            )
        }
    }

    /**
     * Reads a small text answer with a hard size cap, checking the running
     * total as each chunk arrives and stopping the moment it passes
     * [maxBytes], so an oversized answer is never held whole in memory.
     */
    internal fun readTextLimited(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw UpdateException("更新資料異常地大，已停止更新。")
            }
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Fetches the latest release. One attempt; a failure is the caller's to show. */
    fun fetchLatest(currentVersion: String): Release {
        val json = fetchText(LATEST_RELEASE_URL, MAX_JSON_BYTES, githubApi = true, currentVersion)
        return parseRelease(json)
    }

    /**
     * Downloads [release]'s APK into [dir] and returns it only if its SHA-256
     * matches the published `.sha256`. On any mismatch or failure the partial
     * file is deleted, so nothing unverified is left lying around to install.
     */
    fun downloadVerified(release: Release, dir: File, currentVersion: String): File {
        val expected = parseSha256(
            fetchText(release.sha256Url, MAX_SHA_BYTES, githubApi = false, currentVersion)
        )
        dir.mkdirs()
        val dest = safeApkFile(dir, release.apkName)
        try {
            val actual = download(release.apkUrl, dest, currentVersion)
            if (actual != expected) {
                throw UpdateException(
                    "下載檔案的 SHA-256 與校驗值不符，已刪除下載檔並停止安裝。\n" +
                        "預期：$expected\n實際：$actual"
                )
            }
            return dest
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    private fun open(url: String, currentVersion: String, githubApi: Boolean): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            // Every hop, the first address included: HTTPS on a GitHub host only.
            checkUpdateUrl(current)
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "GanderOffice/$currentVersion")
            if (githubApi) {
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrEmpty()) {
                    throw UpdateException("更新伺服器回應 $code 但沒有給轉向位址。")
                }
                current = URL(URL(current), location).toString()
            } else if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                throw UpdateException("更新伺服器回應 HTTP $code，已停止更新。")
            } else {
                return conn
            }
        }
        throw UpdateException("更新下載轉向次數過多，已停止更新。")
    }

    private fun fetchText(
        url: String,
        maxBytes: Int,
        githubApi: Boolean,
        currentVersion: String,
    ): String {
        val conn = try {
            open(url, currentVersion, githubApi)
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException("連不上更新伺服器：${e.message ?: e.javaClass.simpleName}")
        }
        try {
            conn.inputStream.use { input ->
                return readTextLimited(input, maxBytes)
            }
        } catch (e: IOException) {
            throw UpdateException("讀取更新資料失敗：${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    /** Streams [url] to [dest], returning the SHA-256 of what was written. */
    private fun download(url: String, dest: File, currentVersion: String): String {
        val conn = try {
            open(url, currentVersion, githubApi = false)
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException("連不上更新伺服器：${e.message ?: e.javaClass.simpleName}")
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_APK_BYTES) {
                            throw UpdateException("下載檔案異常地大，已停止更新。")
                        }
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
            if (total == 0L) throw UpdateException("下載到的安裝檔是空的，已停止更新。")
            return digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: IOException) {
            throw UpdateException("下載更新失敗：${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }
}
