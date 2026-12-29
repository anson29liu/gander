package com.arjun.gander

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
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
    fun aReleaseWithSeveralApksIsRefusedUnlessOneIsThisForks() {
        val ambiguous = releaseJson(
            assets = """
                [
                  {"name": "a.apk", "browser_download_url": "https://github.com/x/a.apk"},
                  {"name": "b.apk", "browser_download_url": "https://github.com/x/b.apk"},
                  {"name": "a.apk.sha256", "browser_download_url": "https://github.com/x/a.apk.sha256"}
                ]
            """
        )
        assertThrows(UpdateCheck.UpdateException::class.java) {
            UpdateCheck.parseRelease(ambiguous)
        }
        val named = releaseJson(
            assets = """
                [
                  {"name": "other.apk", "browser_download_url": "https://github.com/x/other.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk"},
                  {"name": "GanderOffice-2.16-office.2.apk.sha256",
                   "browser_download_url": "https://github.com/x/GanderOffice-2.16-office.2.apk.sha256"}
                ]
            """
        )
        assertThat(UpdateCheck.parseRelease(named).apkName)
            .isEqualTo("GanderOffice-2.16-office.2.apk")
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
    fun sha256HexMatchesTheKnownDigestOfAbc() {
        // FIPS 180-4 example: SHA-256("abc").
        assertThat(UpdateCheck.sha256Hex("abc".toByteArray())).isEqualTo(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        )
    }
}
