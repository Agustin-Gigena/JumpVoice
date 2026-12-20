package com.agustingigena.jumpvoice.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GitHubReleaseParserTest {
    @Test
    fun selectsNewestReleaseWithApkAndParsesDigest() {
        val json = """
            [
              {
                "tag_name": "v1.2.0",
                "draft": false,
                "assets": [
                  {"name": "notes.txt", "browser_download_url": "https://example.test/notes.txt"},
                  {"name": "JumpVoice-1.2.0-debug.apk", "browser_download_url": "https://example.test/debug.apk"},
                  {"name": "JumpVoice-1.2.0.apk", "browser_download_url": "https://example.test/release.apk", "digest": "sha256:ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef0123456789"}
                ]
              },
              {
                "tag_name": "v1.1.0",
                "draft": false,
                "assets": [
                  {"name": "JumpVoice-1.1.0.apk", "browser_download_url": "https://example.test/old.apk"}
                ]
              },
              {
                "tag_name": "v9.9.9",
                "draft": true,
                "assets": [
                  {"name": "JumpVoice-9.9.9.apk", "browser_download_url": "https://example.test/draft.apk"}
                ]
              }
            ]
        """.trimIndent()

        val update = GitHubReleaseParser.parseLatestUpdate(json, "1.0.0")

        assertEquals("v1.2.0", update?.tag)
        assertEquals("1.2.0", update?.version)
        assertEquals("https://example.test/release.apk", update?.apkUrl)
        assertEquals("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789", update?.expectedSha256)
    }

    @Test
    fun ignoresSameOrOlderVersionsAndReleasesWithoutApk() {
        val json = """
            [
              {"tag_name": "v1.0.0", "draft": false, "assets": [{"name": "JumpVoice-1.0.0.apk", "browser_download_url": "https://example.test/same.apk"}]},
              {"tag_name": "v0.9.0", "draft": false, "assets": [{"name": "JumpVoice-0.9.0.apk", "browser_download_url": "https://example.test/old.apk"}]},
              {"tag_name": "v2.0.0", "draft": false, "assets": [{"name": "notes.txt", "browser_download_url": "https://example.test/notes.txt"}]}
            ]
        """.trimIndent()

        assertNull(GitHubReleaseParser.parseLatestUpdate(json, "1.0.0"))
    }

    @Test
    fun detectsPlayStoreInstallerAndComparesVersionParts() {
        assertTrue(GitHubReleaseParser.isPlayStoreInstaller("com.android.vending"))
        assertFalse(GitHubReleaseParser.isPlayStoreInstaller(null))
        assertFalse(GitHubReleaseParser.isPlayStoreInstaller("com.example.store"))
        assertTrue(GitHubReleaseParser.isNewer("v1.10.0", "1.9.9"))
        assertFalse(GitHubReleaseParser.isNewer("v1.0.0", "1.0.0"))
        assertFalse(GitHubReleaseParser.isNewer("v1.0.0", "1.0.1"))
    }
}
