package com.arjun.gander

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The manual update check's decisions, without the network: which tag means which
 * version, which release is newer, which assets a release must carry, and what a
 * `.sha256` file may say. The fetching itself is one fixed URL and is exercised
 * only by hand; everything that could pick the wrong thing to install is here.
 *
 * Robolectric because org.json lives in the Android framework.
 */
@RunWith(AndroidJUnit4::class)
class UpdateCheckTest {

    private fun releaseJson(
        tag: String = "office-v2.16-office.2",
        assets: String = """
            [
              {"name": "GanderOffice-2.16-office.2.apk",
               "browser_download_url": "https://github.com/anson29liu/gander/releases/download/office-v2.16-office.2/GanderOffice-2.16-office.2.apk"},
              {"name": "GanderOffice-2.16-office.2.apk.sha256",
               "browser_download_url": "https://github.com/anson29liu/gander/releases/download/office-v2.16-office.2/GanderOffice-2.16-office.2.apk.sha256"}
            ]
        """,
    ): String = """
        {
          "tag_name": "$tag",
          "name": "Gander Office 2.16-office.2",
          "body": "修正與改進。",
          "assets": $assets
        }
    """

    @Test
    fun theLatestReleaseUrlIsFixedToThisFork() {
        assertThat(UpdateCheck.LATEST_RELEASE_URL).isEqualTo(
            "https://api.github.com/repos/anson29liu/gander/releases/latest"
        )
    }

    @Test
    fun tagsNameTheirVersion() {
        assertThat(UpdateCheck.versionOfTag("office-v2.16-office.1"))
            .isEqualTo("2.16-office.1")
        assertThat(UpdateCheck.versionOfTag("v2.16-office.1")).isEqualTo("2.16-office.1")
        assertThat(UpdateCheck.versionOfTag("2.16-office.1")).isEqualTo("2.16-office.1")
        assertThat(UpdateCheck.versionOfTag("v2.17")).isEqualTo("2.17")
    }

    @Test
    fun anUnrecognisableTagIsRefusedRatherThanGuessed() {
        for (tag in listOf("", "latest", "office-", "v2.16-beta", "2.16.office.1", "v2")) {
            // "v2" is a plain major version and is accepted; the rest are not.
            if (tag == "v2") continue
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.versionOfTag(tag)
            }
        }
    }

    @Test
    fun versionsOrderSegmentBySegment() {
        assertThat(UpdateCheck.isNewer("2.16-office.2", "2.16-office.1")).isTrue()
        assertThat(UpdateCheck.isNewer("2.16-office.1", "2.16-office.1")).isFalse()
        assertThat(UpdateCheck.isNewer("2.16-office.1", "2.16-office.2")).isFalse()
        assertThat(UpdateCheck.isNewer("2.17-office.1", "2.16-office.9")).isTrue()
        assertThat(UpdateCheck.isNewer("2.16-office.10", "2.16-office.9")).isTrue()
        assertThat(UpdateCheck.compareVersions("2.16", "2.16.0")).isEqualTo(0)
    }

    @Test
    fun aReleaseParsesToItsApkAndChecksum() {
        val release = UpdateCheck.parseRelease(releaseJson())
        assertThat(release.tag).isEqualTo("office-v2.16-office.2")
        assertThat(release.version).isEqualTo("2.16-office.2")
        assertThat(release.apkName).isEqualTo("GanderOffice-2.16-office.2.apk")
        assertThat(release.sha256Name).isEqualTo("GanderOffice-2.16-office.2.apk.sha256")
        assertThat(release.notes).contains("修正")
    }

    @Test
    fun aReleaseWithoutAChecksumIsRefused() {
        val json = releaseJson(
            assets = """
                [{"name": "GanderOffice-2.16-office.2.apk",
                  "browser_download_url": "https://github.com/x/y.apk"}]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(json)
        }
    }

    @Test
    fun aReleaseWithSeveralApksIsRefusedEvenIfOneIsThisForks() {
        // No picking the least wrong asset: a second APK of any name, or a
        // duplicate of the right one, refuses the whole release.
        for (assets in listOf(
            """
                [
                  {"name": "a.apk", "browser_download_url": "https://github.com/x/a.apk"},
                  {"name": "b.apk", "browser_download_url": "https://github.com/x/b.apk"},
                  {"name": "a.apk.sha256", "browser_download_url": "https://github.com/x/a.apk.sha256"}
                ]
            """,
            """
                [
                  {"name": "other.apk", "browser_download_url": "https://github.com/x/other.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """,
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/y/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """,
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.parseRelease(releaseJson(assets = assets))
            }
        }
    }

    @Test
    fun theChecksumMustBeExactlyTheApksOwnNamePlusSha256() {
        // The one pairing that may install, checked by aReleaseParsesToItsApkAndChecksum.
        // Every other shape refuses the whole release: a differently named
        // checksum is not a fallback, a duplicate is ambiguous, and a missing
        // one is not waved through.
        for (assets in listOf(
            // Wrong name: some other .sha256 beside the right APK
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "checksums.sha256",
                   "browser_download_url": "https://github.com/x/checksums.sha256"}
                ]
            """,
            // Wrong version in the checksum name
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.1.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.1.apk.sha256"}
                ]
            """,
            // The right checksum, plus a second one of any name
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"},
                  {"name": "extra.sha256",
                   "browser_download_url": "https://github.com/x/extra.sha256"}
                ]
            """,
            // A duplicate of the right checksum
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/y/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """,
            // Missing altogether
            """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"}
                ]
            """,
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.parseRelease(releaseJson(assets = assets))
            }
        }
    }

    @Test
    fun theTagAndAssetNamesMustAgreeOnTheVersion() {
        // Tag office-v<version>, APK GanderOffice-<version>.apk, checksum its
        // own name plus .sha256: any disagreement refuses the release, so a
        // mislabelled release cannot install a different version than it says.
        for (tag in listOf(
            "v2.16-office.2",
            "2.16-office.2",
            "office-2.16-office.2",
            "office-v2.16-office.3",
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.parseRelease(releaseJson(tag = tag))
            }
        }
        // An APK naming another version than the tag, checksum matching it
        val mismatched = releaseJson(
            assets = """
                [
                  {"name": "GanderOffice-2.16-office.3.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.3.apk"},
                  {"name": "GanderOffice-2.16-office.3.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.3.apk.sha256"}
                ]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(mismatched)
        }
    }

    @Test
    fun aNonHttpsAssetIsRefused() {
        val json = releaseJson(
            assets = """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "http://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(json)
        }
    }

    @Test
    fun malformedReleaseDataIsRefused() {
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease("not json")
        }
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease("""{"assets": []}""")
        }
    }

    @Test
    fun anIncompleteAssetRefusesTheWholeRelease() {
        // An asset missing its name or download address, or carrying either
        // in the wrong type, is never silently ignored: ignored, it could be
        // the second APK the uniqueness check exists to refuse. Each case
        // sits beside an otherwise valid APK + checksum pair.
        val good = """
              {"name": "GanderOffice-2.16-office.2.apk",
               "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
              {"name": "GanderOffice-2.16-office.2.apk.sha256",
               "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
        """
        for (bad in listOf(
            """{"name": "extra.apk"}""",
            """{"browser_download_url": "https://github.com/x/extra.apk"}""",
            """{"name": "", "browser_download_url": "https://github.com/x/extra.apk"}""",
            """{"name": "extra.apk", "browser_download_url": "  "}""",
            """{"name": 42, "browser_download_url": "https://github.com/x/extra.apk"}""",
            """{"name": "extra.apk", "browser_download_url": true}""",
            """{"name": null, "browser_download_url": "https://github.com/x/extra.apk"}""",
            """"extra.apk"""",
            """null""",
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.parseRelease(releaseJson(assets = "[$good, $bad]"))
            }
        }
    }

    @Test
    fun aChecksumFileIsReadAsSha256sumWritesIt() {
        val hash = "a".repeat(64)
        assertThat(UpdateCheck.parseSha256("$hash  GanderOffice-2.16-office.2.apk\n"))
            .isEqualTo(hash)
        assertThat(UpdateCheck.parseSha256(hash.uppercase())).isEqualTo(hash)
        for (bad in listOf("", "xyz", "a".repeat(63), "g".repeat(64))) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.parseSha256(bad)
            }
        }
    }

    @Test
    fun aLoneApkUnderAnyOtherNameIsRefused() {
        val json = releaseJson(
            assets = """
                [
                  {"name": "app-release.apk",
                   "browser_download_url": "https://github.com/x/app-release.apk"},
                  {"name": "app-release.apk.sha256",
                   "browser_download_url": "https://github.com/x/app-release.apk.sha256"}
                ]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(json)
        }
    }

    @Test
    fun anUppercaseHttpsSchemeIsAcceptedAndAnotherHostIsNot() {
        val upper = releaseJson(
            assets = """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "HTTPS://GITHUB.COM/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "Https://Objects.GitHubUserContent.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """
        )
        assertThat(UpdateCheck.parseRelease(upper).apkName)
            .isEqualTo("GanderOffice-2.16-office.2.apk")
        val elsewhere = releaseJson(
            assets = """
                [
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://example.com/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(elsewhere)
        }
    }

    @Test
    fun onlyHttpsOnAGithubHostMayBeFetched() {
        for (ok in listOf(
            "https://api.github.com/repos/anson29liu/gander/releases/latest",
            "https://github.com/anson29liu/gander/releases/download/x/GanderOffice-1.apk",
            "https://objects.githubusercontent.com/github-production-release-asset/x",
            "HTTPS://GitHub.com/x",
        )) {
            UpdateCheck.checkUpdateUrl(ok)
        }
        for (bad in listOf(
            "http://github.com/x",
            "https://example.com/x",
            "https://github.com.example.com/x",
            "https://github.com@evil.example/x",
            "https://github.com:8443/x",
            "https://api.github.com.evil.example/x",
            "not a url",
            "",
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.checkUpdateUrl(bad)
            }
        }
    }

    /** Counts what was actually pulled from it, so "stopped early" is checkable. */
    private class CountingStream(private val bytes: ByteArray) : InputStream() {
        var read = 0
            private set
        private val inner = ByteArrayInputStream(bytes)
        override fun read(): Int = inner.read().also { if (it >= 0) read++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            inner.read(b, off, len).also { if (it > 0) read += it }
    }

    @Test
    fun anOversizedAnswerIsRefusedWithoutBeingReadWhole() {
        val stream = CountingStream(ByteArray(1_000_000) { 'a'.code.toByte() })
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.readTextLimited(stream, maxBytes = 4_096)
        }
        // Stopped at the first chunk past the cap, not after the whole megabyte.
        assertThat(stream.read).isAtMost(4_096 + 8 * 1024)
    }

    @Test
    fun anAnswerAtOrUnderTheCapIsRead() {
        assertThat(
            UpdateCheck.readTextLimited(
                ByteArrayInputStream("hello".toByteArray()), maxBytes = 5
            )
        ).isEqualTo("hello")
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.readTextLimited(
                ByteArrayInputStream("hello!".toByteArray()), maxBytes = 5
            )
        }
    }

    @Test
    fun aDownloadNameCannotLeaveTheUpdatesDirectory() {
        val dir = File(System.getProperty("java.io.tmpdir"), "gander-office-updates-test")
        val dest = UpdateCheck.safeApkFile(dir, "GanderOffice-2.16-office.2.apk")
        assertThat(dest.canonicalFile.parentFile).isEqualTo(dir.canonicalFile)
        for (bad in listOf(
            "",
            "..",
            "../GanderOffice-2.16-office.2.apk",
            "..\\GanderOffice-2.16-office.2.apk",
            "GanderOffice-../evil.apk",
            "GanderOffice-2.16-office.2.apk/evil",
            "/tmp/GanderOffice-2.16-office.2.apk",
            "GanderOffice-2.16-office.2.apk ",
            " GanderOffice-2.16-office.2.apk",
            "GanderOffice-<x>.apk",
            "GanderOffice-2.16-office.2.APK",
            "ganderoffice-2.16-office.2.apk",
            "other.apk",
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.safeApkFile(dir, bad)
            }
        }
    }

    @Test
    fun theArchiveMustBeThisAppAndNewer() {
        val own = "io.github.anson29liu.ganderoffice"
        // Same package, the promised versionName, newer versionCode: the one
        // shape that may install.
        UpdateCheck.checkArchiveIdentity(own, 55, "2.16-office.2", "2.16-office.2", own, 54)
        for ((pkg, code, name) in listOf(
            Triple("com.example.other", 99L, "2.16-office.2"),
            Triple(null, 99L, "2.16-office.2"),
            Triple(own, 54L, "2.16-office.2"),
            Triple(own, 53L, "2.16-office.2"),
            // A versionName other than the tag promised, or none at all
            Triple(own, 99L, "2.16-office.3"),
            Triple(own, 99L, null),
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.checkArchiveIdentity(pkg, code, name, "2.16-office.2", own, 54)
            }
        }
    }

    @Test
    fun theArchiveMustCarryTheInstalledCopysSigningCertificate() {
        val own = UpdateCheck.signingFingerprints(listOf("certificate-a".toByteArray()))
        val same = UpdateCheck.signingFingerprints(listOf("certificate-a".toByteArray()))
        val other = UpdateCheck.signingFingerprints(listOf("certificate-b".toByteArray()))
        // Fingerprints are the certificates' SHA-256, and the same signer passes
        assertThat(own).containsExactly(UpdateCheck.sha256Hex("certificate-a".toByteArray()))
        UpdateCheck.checkSigningFingerprints(own, same)
        // A different signer is a different publisher, however good its .sha256
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.checkSigningFingerprints(own, other)
        }
        // An extra signer beside the right one is a different set, too
        val extra = UpdateCheck.signingFingerprints(
            listOf("certificate-a".toByteArray(), "certificate-b".toByteArray())
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.checkSigningFingerprints(own, extra)
        }
        // No readable signer on either side refuses rather than waves through
        for ((mine, theirs) in listOf(
            own to emptySet(),
            emptySet<String>() to same,
            emptySet<String>() to emptySet(),
        )) {
            assertThrows(UpdateCheck.UpdateException::class.java) {
                UpdateCheck.checkSigningFingerprints(mine, theirs)
            }
        }
        // Missing or empty certificates fingerprint to nothing readable
        assertThat(UpdateCheck.signingFingerprints(null)).isEmpty()
        assertThat(UpdateCheck.signingFingerprints(listOf(null, ByteArray(0)))).isEmpty()
    }

    @Test
    fun sha256HexMatchesTheKnownDigestOfAbc() {
        // FIPS 180-4 example: SHA-256("abc").
        assertThat(UpdateCheck.sha256Hex("abc".toByteArray())).isEqualTo(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        )
    }
}
